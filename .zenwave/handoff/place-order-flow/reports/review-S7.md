VERDICT: PASS
SLICE: S7   RANGE: 7b13531..08564bb   (reviewer: claude-sonnet; checkout .zenwave/work/review-S7 at 08564bb)
SUITE: cd .zenwave/work/review-S7 && mvn -q verify -Dmaven.test.failure.ignore=true -> passed, 0 failures, 0 errors, 0 skipped, no flaky, no rerun.
  Surefire 41 tests (12 classes), Failsafe 36 tests (12 classes, incl. PaymentConsumersRetryDlqIT 4/4, StreamBindingsIntegrationTest 1/1,
  PlaceOrderFlow{Cancelled 4, Completed 1, LateAuthorization 1, ReservationExpired 1, StockGone 1}IT, TransactionalOutboxIntegrationTest 2/2).
  One Spring context for all ITs: the log has a single "Started ... in N seconds" line (InventoryApiIntegrationTest, first IT) and one compose stack.
  Before start: docker ps showed only two other projects' Ryuk containers, nothing on 5632/9292/8281/2381. No container timeout, no rerun needed.
  Duration: about 11-12 min (compile done 01:05:44, last test 01:16:15), above the 6-8 min expected. Cause is the environment, not T-39:
  `docker compose up` through Testcontainers took 3 min 36 s to create the docker:24.0.2 container (01:08:00 -> 01:11:36, copying the
  compose dir) plus about 70 s waiting for the services; the Spring context itself started in about 75 s (01:12:45 -> 01:14:00).
BASELINE: untouched (git diff --stat over *.zfl *.zdl *openapi*.yml *asyncapi*.yml src/test/resources/data* lists nothing; the contract
  ../catalog-inventory-api/asyncapi-client.yml is outside the repo and not in the range). Commits carry AI-Agent / AI-Model / AI-Orchestrator
  trailers; only the orchestrator's "board:" commits touch docs/tasks.md.

MODEL AXIS
(contract x-error-topics vs the code)
- NOTE  T-39 config/KafkaConsumersConfiguration.java:47,56,101-125  Topic names match the contract. addressTemplate
  ${groupId}.__.${channel.address}.${suffix} is built as groupId + ".__." + <main topic> + "." + suffix, groupId from
  spring.kafka.consumer.group-id = catalog_inventory (= x-groupId). RETRY_SUFFIXES = retry-5s / retry-30s / retry-5m, in the contract's
  order and count (retryTopics: 3). The "dlq" suffix is ADR 0006's own choice, as the prompt says (DLQ_SUFFIX javadoc says it too).
  The IT asserts them with independent literals (PaymentConsumersRetryDlqIT.java:63-66,70-72), and listenersSubscribeToTheContractTopics
  checks all 4 addresses x (main + 3 retry + dlq) are subscribed. Confirmed in the run log: records were published to
  catalog_inventory.__.payments-processing.payment-void-failed.event.avro.v1.dlq / .retry-5m.
- NOTE  T-39 config/KafkaConsumersConfiguration.java:51-56  The suffix names (5s/30s/5m) are fixed while the delays are properties
  (arcadia.kafka.consumer-retry.delays). Changing the delays in production would leave topic names that no longer say the delay.
  Only the test profile does it (200/300/400 ms), so no harm today. The Assert on the count of delays is good.
(what is retried)
- NOTE  T-39 KafkaConsumersConfiguration.java:84-86  Retried: every exception except IllegalArgumentException and IllegalStateException
  (notRetryOn + traversingCauses) and Spring Kafka's fatal defaults (deserialization errors). Confirmed by running: a
  TransientDataAccessResourceException walks main -> retry-5s -> retry-30s -> retry-5m -> dlq, 4 attempts, original Avro payload in every
  topic and kafka_exception-* / original-topic headers on the DLQ copy (IT :84-110). IllegalStateException: 1 attempt, goes to the DLQ,
  nothing on retry-5s (IT :113-139). Garbage bytes: ErrorHandlingDeserializer, straight to the DLQ, original bytes preserved
  (IT :141-168). This matches ADR 0006 and the T-39 task. The domain's error cases (ADR 0002) throw IllegalStateException, so a
  missing position or a bad state does not burn 5.5 min of retries.
(idempotency and ordering)
- NOTE  T-39 InventoryServiceImpl.releaseStock:134-139  releaseStock stays idempotent under redelivery: no reservations, or all already
  RELEASED -> returns without a change and without an event (ADR 0002). A retried or redelivered message that failed before commit
  rolled back, one that failed after (e.g. the listener) finds RELEASED and is a no-op. The event goes through the outbox in the same
  transaction (ADR 0003), unchanged.
- NOTE  T-39  Ordering per orderId is lost once a message moves to a retry topic (up to 5 s / 30 s / 5 min later, while later records of
  the same key on the main topic go on). Acceptable for releaseStock: it is the only command the four listeners call, it is idempotent,
  the four events are on four different topics anyway (no cross-topic order existed), and any of them leaves the same end state
  (RELEASED, counters moved once). Only the recorded releaseReason depends on which event lands first (DECLINED vs RETRY_EXHAUSTED vs
  VOIDED vs VOID_FAILED), which was already true across topics. No flow outcome of the ZFL depends on the order.
(SCS consumers gone, producers and outbox)
- NOTE  T-39 application.yml:64-66, StreamBindingsIntegrationTest.java:46-52  No SCS consumer binding is left: no -in-0 binding, no
  spring.cloud.function.definition, spring.cloud.stream.function.autodetect=false (so the generated function beans in target/ are not
  bound). The IT asserts all three, and the suite is green. Producers (4 out bindings), the outbox (TransactionalOutboxIntegrationTest 2/2)
  and the flow ITs that publish and consume events (all 5 PlaceOrderFlow ITs) work.
(retry/DLQ template)
- NOTE  T-39 KafkaConsumersConfiguration.java:127-137,139-144  The retry/DLQ KafkaTemplate is built from
  kafkaProperties.buildProducerProperties(), so it carries spring.kafka.properties.schema.registry.url; Avro (SpecificRecord) goes through
  KafkaAvroSerializer, byte[] (undeserializable record) through ByteArraySerializer, via DelegatingByTypeSerializer. It is only used by
  the RetryTopicConfiguration, not a bean, and its factory is destroyed in destroy(): no second producer for the business events (those
  stay on the SCS outbox producers). Proven by the Avro copies read back in every retry topic and the DLQ.
- NOTE  T-39 same place  UNCONFIRMED: KafkaAvroSerializer auto-registers a schema subject per retry/DLQ topic (<topic>-value, default
  TopicNameStrategy, ADR 0004). If production disables auto.register.schemas, these 4 x 4 subjects must be registered by whoever
  creates the topics. Settled by: the production schema registry policy (not in the repo).
- NOTE  T-39 (Spring Kafka behavior seen in the run log)  Spring Kafka also starts a listener on each DLQ topic (consumer group
  catalog_inventory-dlt, default handler: logs "Received message in dlt listener"). The listenersSubscribeToTheContractTopics test
  includes the DLQ topics because of it. A raw-bytes record in the DLQ makes that DLT listener log an ERROR ("threw an error at topic
  ...dlq and won't be retried. No further action will be taken") once; no loop, no effect on the DLQ. The DLQ copy stays in the topic.
  Fine, but the DLQ is not only "for a person": say so or set a no-op DLT handler if the noise is unwanted (not required by the task).
(tests)
- NOTE  T-39 PaymentConsumersRetryDlqIT  The retry and DLQ paths are proven only through the PaymentVoidFailed consumer (the one with the
  failing double). The retry configuration is one RetryTopicConfiguration for the four topics, and the subscription test covers all four,
  so this is enough; the other three consumers' mapping is covered by the unit and flow ITs. Assertions are independent of the code (literal
  topic names, bytes read with a plain KafkaConsumer, attempts counted by the double); they prove behavior.
- NOTE  T-40 InventoryBackofficeServiceTest.java:58,98,141,157  Four assertThrows(RuntimeException) became IllegalStateException, like
  InventoryServiceTest; the unused inventoryBackofficeServiceMapper field is removed from InventoryBackofficeServiceImpl (the mapper
  interface itself is generated structure, left alone; nothing else references the field). Overlay duration/known-failing lines updated
  as the task says. Matches the task; suite green.

STANDARDS AXIS
- SHOULD FIX  docs/zenwave-sdd-overlay.md:76-78  The overlay says how the retry topics are named but not who creates them. In production
  arcadia.kafka.consumer-retry.auto-create-topics is false (application.yml:88-90), so nobody creates the 12 retry topics and 4 DLQ topics
  unless the platform does; ADR 0006 says only "topics are created from the contract's silver / compliance configurations". Add to the
  overlay: the 16 topics are created by the platform (silver/compliance) before deploy, and in tests Spring Kafka creates them
  (application-test.yml sets auto-create-topics: true, 1 partition). Also record the UNCONFIRMED point below.
- NOTE  KafkaConsumersConfiguration.java:76-78  UNCONFIRMED: the retry/DLQ publisher keeps the original partition, so a retry/DLQ topic
  created with fewer partitions than the source topic breaks the publish (the test topics have 1 partition, as do the sources). Settled by:
  the silver / compliance configs of api-contract-commons (partitions) against the payments source topics. Worth one line in the overlay
  next to the item above.
- NOTE  docs/zenwave-sdd-overlay.md:107 (full-suite duration)  This run took about 11-12 min (3 min 36 s of it creating the compose
  container, environment), against 349 s recorded for review-S6. The orchestrator should record it as such when it updates the line
  (the new IT adds about 20 s of retry delays and a topic-creating context).
- NOTE  ArchitectureTest placement  Listener in adapters.events (PaymentsEventsKafkaListener), configuration in config
  (KafkaConsumersConfiguration), test double in the test tree's config package: both ArchitectureTest rules pass in the run (2/2). The
  listener does not use config, and config -> adapters.events (the topic constants) is allowed by the rules (config ignored).
- NOTE  PaymentsEventsKafkaListener.java  Reads like the generated consumers it replaces (builds the generated *Headers, calls the same
  I<Event>ConsumerService), javadoc says why; four near-identical methods follow the generated shape, acceptable until the generator emits
  these (ADR 0006 consequences).
- NOTE  TestPaymentConsumersConfiguration.java  The @Primary double of IPaymentVoidFailedEventV1ConsumerService is on @Profile("test"),
  found by component scan, so every IT and the one context share it; it defaults to the real PaymentVoidFailedConsumerService
  (orders not registered by a test pass through) and the only state is per-orderId maps. The flow ITs consuming PaymentVoidFailed
  go through it unchanged. No @MockBean / @DirtiesContext / property override in any IT: one context confirmed in the log.
- NOTE  application.yml / application-test.yml  Consumers config sits under spring.kafka.consumer (ErrorHandlingDeserializer delegating to
  KafkaAvroDeserializer, group-id, earliest) next to the producers' ADR 0004 settings; the test profile only shortens delays and enables
  topic auto-creation. Commit trailers and the "unsigned AFK commit" rule from AGENTS.md respected.

PROPOSALS: none written (no model gap: the contract was followed as written; the only gap is the DLQ suffix, which ADR 0006 settled).
NOT CHECKED:
- Production topic creation, partition counts and schema-registry auto-register policy of the retry/DLQ topics (platform, outside the repo).
- Behavior with a real 5 min retry delay (the IT uses 200/300/400 ms); max.poll.interval vs retry-5m is handled by Spring Kafka's
  partition pause, not verified here.
- Consumer group names of the retry/DLT containers (catalog_inventory-retry-N, -dlt) against any platform ACL.
- docs/tasks.md and the overlay were not edited (read-only review); the overlay lines above are for the orchestrator.
