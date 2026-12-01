VERDICT: PASS
SLICE: S3   RANGE: bb47861..8bcad35
REVIEWER: claude-code claude-opus-5-5 (implementers: claude-sonnet T-14 T-29 T-17 T-18; grok grok-4.7 T-15 T-16 T-32)
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true (in .zenwave/work/review-S3) -> 57 tests, 52 passed, 5 failed, 0 flaky (one run)
  - Surefire 25 / 2 errors: InventoryBackofficeApiControllerTest.receiveStockTest, .adjustStockTest (T-27, T-28)
  - Failsafe 32 / 3 failures: InventoryBackofficeApiIntegrationTest.testCreateInventoryPosition_201 ($.availableQuantity null, T-26),
    .testReceiveStock_201 / .testAdjustStock_201 (404, T-27 / T-28)
  - These are the same 5 as review-S1/S2. All are on the overlay baseline list and owned by later tasks.
  - Every S0..S3 test passes: InventoryServiceTest (11, incl. releaseStockTest, releaseStockFromConfirmedTest,
    releaseStockRedeliveryTest, releaseStockUnknownOrderTest), the 4 Payment*ConsumerServiceTest, ArchitectureTest (2),
    StreamBindingsIntegrationTest, PlaceOrderFlowCancelledIT (4: voidFailed, declined, retryExhausted, voided),
    TransactionalOutboxIntegrationTest (2), PlaceOrderFlowCompletedIT, PlaceOrderFlowStockGoneIT, and the repository and API ITs.
  - The app log shows 4 consumer-driven releaseStock calls on container-0-C-1 (16:50:40.851, 41.307, 53.998, 57.967) and
    1 more at 51:01.787. It shows no consumer exception. mvn spotless:check is clean. The working tree is clean after the run.
BASELINE: untouched (git diff --stat on *.zfl, *.zdl, *openapi*.yml, *asyncapi*.yml, src/test/resources/data* is empty)

FIX ROUND (review-S2 SHOULD FIX, carried as T-32)
- resolved  PlaceOrderFlowStockGoneIT.java:132  auto.offset.reset is now earliest. The fresh orderId still filters, so the
  "no event" check cannot miss a record sent before the group is assigned.
- resolved  PlaceOrderFlowStockGoneIT.java:33-39  The Javadoc now claims only what the test proves: two topics, from earliest,
  matched by orderId during the wait.
- resolved  PlaceOrderFlowCompletedIT.java:146,151  KAFKA_BOOTSTRAP_SERVERS comes from Environment.getRequiredProperty, and
  SCHEMA_REGISTRY_URL has the localhost fallback. This matches StockGoneIT (review-S1 standards NOTE).
- open on the board: T-32 is still [/] at 8bcad35. The orchestrator closes it.

MODEL AXIS
- NOTE  T-14 InventoryServiceImpl.java:125-163  releaseStock matches the model lines, confirmed by reading and by tests.
  - Model lines: domain-model.zdl:98-102, 173-179, 197-207; place-order-flow.zfl:255-266; ADR 0002.
  - It loads by orderId. With no rows, or with every row RELEASED, it returns with no change and no event (ZDL :173, ADR 0002).
  - Otherwise it guards with ensureCanReleaseStock (RESERVED or CONFIRMED) and sets RELEASED, releasedAt from the Clock and
    releaseReason = input.reason.
  - Counters are applied per line: from RESERVED available+q reserved-q, from CONFIRMED available+q sold-q.
  - It persists, then emits exactly one StockReleased per order with orderId, reason, releasedAt and items
    (reservationId, sku, quantity). EventsMapperImpl maps all fields. It passes a StockReleasedHeaders object, as the T-14
    board note asks.
  - Nothing is out of scope.
- NOTE  T-14 InventoryServiceImpl.java:130-135  An order with some lines RELEASED and others RESERVED or CONFIRMED fails the
  guard and throws. It is not a no-op. No chain in data.sql has that shape, and no current command produces it, because
  expire and release act on every line of the order. Recorded for S4/S5 (T-20, T-23). No action now.
- NOTE  T-15/T-16 adapters/events/Payment{VoidFailed,Declined,RetryExhausted,Voided}ConsumerService.java:24-36
  - Each consumer maps payload.orderId to ReleaseStockInput, with the reason taken from the event type (PAYMENT_VOID_FAILED,
    PAYMENT_DECLINED, PAYMENT_RETRY_EXHAUSTED, PAYMENT_VOIDED). It never copies the free-text reason
    (domain-model.zdl:100, zfl:262).
  - The bindings in application.yml:59-80 use the addresses from payments-processing-api/asyncapi.yml:59-96, group
    catalog_inventory and native decoding. The function definition lists all four.
  - The unit tests set a free-text reason and assert the enum reason. That is a real check, not a copy of the code.
  - ArchitectureTest is green (T-15 2nd attempt).
- NOTE  T-17 PlaceOrderFlowCancelledIT.java:113-117  The redelivery check is a negative window of 10 s. The test itself does
  not prove that the second PaymentVoidFailed was consumed before the window closed.
  - In this run, the app log shows the redelivered message handled 0.5 s after the first (16:50:41.307), so the window was
    not blind.
  - releaseStockRedeliveryTest proves the no-op at the service level.
  - To make the IT self-proving, assert that the catalog_inventory group's committed offset on
    payments-processing.payment-void-failed.event.avro.v1 moved past the second record, using AdminClient
    listConsumerGroupOffsets. Optional.
- NOTE  T-17/T-18 PlaceOrderFlowCancelledIT  The catalog side of `end orderCancelled` is proven for all four triggers:
  - declined and retryExhausted start from RESERVED;
  - voided and voidFailed start from CONFIRMED;
  - each publishes StockReleased with the right reason and one SKU-003 item;
  - each reservation ends RELEASED with that reason, and the counters are back to their values from before the order (deltas).
  cancelOrder, OrderCancelled and sendOrderCancelledNotification belong to orders-checkout and notifications, not this repo.
- NOTE  T-29 TransactionalOutboxIntegrationTest  It proves ADR 0003:
  - inside the transaction, one event_publication row and nothing on Kafka for 4 s;
  - after commit, the event arrives and the row is kept;
  - on rollback, no row and nothing on Kafka for 10 s.
- NOTE  T-29 TransactionalOutboxIntegrationTest.java:84-103,106-111  The rollback case leaves behind a committed RESERVED
  reservation (ORD-OUTBOX-*, SKU-002 x1). The reserve in reserve() commits, and only the release is rolled back.
  - Under the fixed test clock, that row has expiresAt 2026-10-14T10:10:00Z, and SKU-002 stays at available -1, reserved +1
    in the shared IT database.
  - Today's tests assert deltas, so nothing breaks.
  - S4 (T-21/T-22): a scheduler that sweeps every RESERVED row past its deadline will also find this row. The T-22 flow
    test must filter by its own orderId. Otherwise, release the reservation in the test's cleanup.
- NOTE  out of the slice's tasks  asyncapi-client.yml:24-104 declares x-error-topics for all four consumed operations
  (3 retry topics, retry-5s/30s/5m, and a DLQ). application.yml configures none of them, and no board task covers them.
  If releaseStock throws in a consumer (for example the mixed-state guard above, or a missing InventoryPosition), the
  binder's default retry runs and the message is dropped. Raise this at the end-of-flow check
  (zenwave-tasks-from-code-and-models). It is not a model gap: the contract already declares the topics.

STANDARDS AXIS
- NOTE  InventoryServiceImpl.java:138,155-156  `positions` is an ArrayList used only to copy bySku.values() before saveAll.
  reserveStock at :107 calls saveAll(positions.values()) directly. Minor duplication of intent.
- NOTE  PlaceOrderFlowCancelledIT.java:125  `message.setOrderId("")` is dead: the lambda overwrites it. declined() differs
  from its siblings (:140, :155) only by this line.
- NOTE  PlaceOrderFlowCancelledIT.java:282  The consumer group prefix "t17-" is also used by the T-18 tests. Cosmetic.
- NOTE  InventoryServiceTest.java:168-182, Payment*ConsumerServiceTest  These tests use more inline FQNs
  (java.util.Set, java.util.stream.Collectors, events.avro.StockReleased/StockReleaseReason), where the file uses imports.
  This is the same pattern as the S1/S2 NOTE.
- NOTE  docs/zenwave-sdd-overlay.md (Commands, baseline list)  The overlay still describes the three
  Payment{Declined,RetryExhausted,Voided} consumers as context-boot stubs "-> T-16". T-16 is done. The person updates the
  overlay. This is not a code finding.
- Otherwise the code follows the conventions:
  - the code sits in the generated-once service, mapper and adapters;
  - @Transactional and the Clock are kept;
  - ADR 0001 holds (ArchitectureTest green); ADR 0002 counters are as specified; ADR 0003 has a test; ADR 0004 holds
    (native decoding, KafkaAvroSerializer in the ITs);
  - every *IT follows the S1 note: fresh orderIds, deltas, Kafka and registry from the Environment;
  - no generated file is edited;
  - commits are unsigned on afk/place-order-flow with AI-Agent, AI-Model and AI-Orchestrator trailers;
  - only the orchestrator's chore commits touch docs/tasks.md.

PROPOSALS: none
NOT CHECKED:
  - The behavior after a consumer exception: retry count and dropped versus parked message. Neither the code nor the
    tests exercise it.
  - The orders-checkout and notifications side of orderCancelled.
  - Concurrent releaseStock and confirmStockReservation on the same order.
  - The wall-clock duration of the suite. It was not timed. The context started in about 174 s, the first IT class.
