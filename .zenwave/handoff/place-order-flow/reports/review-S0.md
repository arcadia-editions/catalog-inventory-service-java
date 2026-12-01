VERDICT: PASS
SLICE: S0   RANGE: 55dbed2..e31e9cf
REVIEWER: claude-code claude-opus-5-5 (implementers: grok grok-4.7)
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true (in .zenwave/work/review-S0) → 38 tests, 30 passed, 8 failed, 0 flaky (one run)
  - Surefire 15 / 3 errors: InventoryApiControllerTest.confirmStockReservationTest (NoSuchElement, T-10),
    InventoryBackofficeApiControllerTest.receiveStockTest / .adjustStockTest (Avro field not set, T-27 / T-28)
  - Failsafe 23 / 5: InventoryApiIntegrationTest.testReserveStock_201 ($.outcome null, T-09), .testConfirmStockReservation_201
    (NoSuchElement, T-10); InventoryBackofficeApiIntegrationTest.testCreateInventoryPosition_201 (T-26),
    .testReceiveStock_201 / .testAdjustStock_201 (404, path sku "", T-27 / T-28)
  - All 8 are on the overlay's baseline list and owned by later tasks. Every S0 test passes: updateTest, the five _400,
    findByOrderIdTest, findBySkuTest, holdsTheFixedTestClock, StreamBindingsIntegrationTest, ArchitectureTest.
  - IT log: the payment-void-failed-event-v1-in-0 binding subscribes to payments-processing.payment-void-failed.event.avro.v1,
    group catalog_inventory. mvn spotless:check clean.
BASELINE: untouched (no *.zfl, *.zdl, openapi/asyncapi, src/test/resources/data* in the range)

MODEL AXIS
- SHOULD FIX  T-08 src/test/java/.../infrastructure/kafka/StreamBindingsIntegrationTest.java:37-635
  Only reads application.yml back (destinations, serializer class names, native flags). It never produces or consumes a
  message, and the test data on the board (C-02 produced, C-12 consumed) is not used, though the Javadoc (:21-24) says it is.
  Binding names are hardcoded (:43-47), so a regenerated rename of the producers' on*BindingName fields would still pass.
  Fix: assert that bindings contain DefaultInventoryEventsProducer.onStockReleasedBindingName /
  onStockReservationConfirmedBindingName and DefaultInventoryBackofficeEventsProducer.onStockReceivedBindingName /
  onStockAdjustedBindingName, and fix the Javadoc. Board `tests:` names InventoryApiIntegrationTest, which proves nothing
  for T-08. The Confluent wire format round trip is first proven by T-11 / T-17 / T-29.
- NOTE  T-08 src/main/resources/application.yml:58-69  The PaymentVoidFailed consumer is now bound, and its adapter
  (adapters/events/PaymentVoidFailedConsumerService.java:23-25) throws UnsupportedOperationException until T-15. There is no
  dead-letter-queue-error-map, so an instance running from afk/place-order-flow before T-15 would log the error and drop
  real PaymentVoidFailed messages. Acceptable only while T-15 lands before the merge.
- NOTE UNCONFIRMED  T-08  With specific.avro.reader: true, the generated consumer expects
  com.arcadiaeditions.payments.processing.events.avro.PaymentVoidFailed. This works only if the payments writer schema
  uses that full name. Otherwise the payload is a GenericRecord and goes to defaultHandler. T-17 settles it, with a message
  serialized by KafkaAvroSerializer from the payments schema.
- NOTE  T-04 test/.../inmemory/StockReservationRepositoryInMemory.java:12-14, InventoryPositionRepositoryInMemory.java:12-14
  No test covers the in-memory twins. On reading, they behave like JPA: findByField returns a List;
  findByUniqueField returns Optional, and throws on duplicates, which cannot happen because sku is unique. The first
  service tests to use them are T-09 / T-10.
- NOTE  T-03  The Clock is injected, but no service sets a timestamp yet (all TODO; no Instant.now in src/main). "Every
  timestamp from the Clock" is only true because there are none, and T-09, T-10, T-14, T-20, T-27 and T-28 must keep it.
  Main uses Clock.systemUTC() (@Profile !test). Test uses TestClock.FIXED, through Spring (TestClockConfiguration) and
  through ServicesInMemoryConfig.

STANDARDS AXIS
- SHOULD FIX  core/application/InventoryServiceImpl.java:50-52, InventoryBackofficeServiceImpl.java:51-53
  Package-private clock() accessors were added to production services only for InventoryServiceTest#holdsTheFixedTestClock
  (InventoryServiceTest.java:36-40). The backoffice accessor is never used. The test asserts the clock that
  ServicesInMemoryConfig.java:22 passes in, so it proves nothing. That is test-only API in production code, against the
  overlay's vertical-test rule: the fixed clock gets proven by the timestamps T-09 asserts (reservedAt and expiresAt).
  Drop both accessors and the test.
- NOTE  merge commits f9e8dc9, d7ab24c, a50cbe6, e31e9cf carry no AI-Agent / AI-Model / AI-Orchestrator trailers.
  AGENTS.md says AFK commits have them (these are the orchestrator's commits). Every feat and board commit has them, and
  all are unsigned.
- NOTE  docs/tasks.md:47  At e31e9cf T-08 is still `[/]` with no `done:`. This is an orchestrator board update.
- Conventions otherwise followed: a profile-gated @Bean in config, like LoggingAspectConfiguration; derived query methods;
  in-memory twins reuse the InMemoryJpaRepository helpers. ADR 0004 is applied as written: serializer, String keys,
  schema.registry.url default, kafka-avro-serializer 8.0.0, Confluent repository, and schema-registry-client removed with
  no remaining use. ADR 0003 binding names match the generated producers (target/generated-sources/zenwave).
  Destinations equal the asyncapi.yml addresses, and the group equals x-groupId. _400 tests: generated-once tests now send
  a null @NotNull field and a real path sku.

PROPOSALS: none
NOT CHECKED: the end-to-end Kafka produce / consume with Confluent framing (no S0 test does it, and no command emits yet).
Compatibility with the real payments-processing and orders-checkout producers and consumers. The suite duration was not
timed.
