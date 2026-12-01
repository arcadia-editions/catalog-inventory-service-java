VERDICT: PASS
SLICE: S1   RANGE: e31e9cf..a62fcf5
REVIEWER: claude-code claude-opus-5-5 (implementers: claude-sonnet T-09 T-10 T-11; grok grok-4.7 T-30 T-31)
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true (in .zenwave/work/review-S1) -> 41 tests, 36 passed, 5 failed, 0 flaky (one run, 337 s)
  - Surefire 17 / 2 errors: InventoryBackofficeApiControllerTest.receiveStockTest, .adjustStockTest (T-27, T-28)
  - Failsafe 24 / 3 failures: InventoryBackofficeApiIntegrationTest.testCreateInventoryPosition_201 ($.availableQuantity null, T-26),
    .testReceiveStock_201 / .testAdjustStock_201 (404, T-27 / T-28)
  - All 5 are on the overlay's baseline list and owned by later tasks. Every S0 and S1 test passes: InventoryServiceTest (7),
    InventoryApiControllerTest (2, incl. confirmStockReservationTest, baseline-failing before T-10), InventoryApiIntegrationTest (4,
    incl. testReserveStock_201, testConfirmStockReservation_201), StreamBindingsIntegrationTest, PlaceOrderFlowCompletedIT,
    repository ITs, ArchitectureTest. mvn spotless:check clean.
  - One Spring context for all 6 IT classes (one "Started", log line 678, 199.6 s of it compose startup). Run order:
    InventoryApi, InventoryBackofficeApi, InventoryPositionRepository, StockReservationRepository, StreamBindings, PlaceOrderFlowCompletedIT (last).
BASELINE: untouched (no *.zfl, *.zdl, openapi/asyncapi, src/test/resources/data* in the range)

S0 FINDINGS (fix round T-30, T-31)
- resolved  SHOULD FIX model axis, StreamBindingsIntegrationTest: binding names now read from
  DefaultInventoryEventsProducer.onStockReleasedBindingName / onStockReservationConfirmedBindingName and
  DefaultInventoryBackofficeEventsProducer.onStockReceivedBindingName / onStockAdjustedBindingName
  (StreamBindingsIntegrationTest.java:37-60; the producers are plain @Component beans, not proxied, so the fields are real).
  The Javadoc (:20-25) no longer claims C-02 / C-12 and says it neither publishes nor consumes. The produce side with Confluent
  framing is now proven by PlaceOrderFlowCompletedIT (KafkaAvroDeserializer, specific reader). The consume side is still T-17.
- resolved  SHOULD FIX standards axis, clock() accessors: removed from InventoryServiceImpl and InventoryBackofficeServiceImpl,
  holdsTheFixedTestClock deleted. The fixed Clock is proven by reserveStockTest (reservedAt, expiresAt = NOW + 10 min) and
  confirmStockReservationTest (confirmedAt).
- resolved  NOTE merge commits without trailers: all 17 commits in the range carry AI-Agent / AI-Model / AI-Orchestrator, unsigned.

MODEL AXIS
- NOTE  T-09 T-10  Behavior matches the model lines and ADR 0002, confirmed by reading and by the tests:
  reserveStock refuses an orderId that already has reservations (T-07). It sums the lines per sku before checking
  availability (G-10), creates one RESERVED reservation per line with UUIDv7 ids (version and variant bits correct,
  UuidV7.java:16-20), sets reservedAt from the Clock and expiresAt +10 min, moves counters -q/+q, and answers RESERVED with
  lines and expiresAt. confirmStockReservation loads by orderId: no rows answers NOT_HELD (ADR 0002), all CONFIRMED answers
  CONFIRMED with no change and no event (C-01), otherwise it sets RESERVED to CONFIRMED + confirmedAt, moves counters
  reserved -q / sold +q per sku, and emits exactly one StockReservationConfirmed with every line (the mapper maps
  reservationId, sku and quantity, EventsMapperImpl:145-147). Nothing out of scope.
- NOTE  T-09 InventoryServiceImpl.java:68-74  An unknown sku or short stock throws IllegalStateException (`TODO T-12`).
  Until T-12 lands, the ADR 0002 / G-09 rule (unknown sku counts as 0, answer UNAVAILABLE) is not met. Owned by T-12.
- NOTE  T-10 InventoryServiceImpl.java:169-170  An order with some line RELEASED (or mixed) throws
  InvalidStateTransitionException instead of answering NOT_HELD (`TODO T-23`). Owned by T-23.
- NOTE  T-10 T-11  As merged at 68470f7, T-10 called the producer without headers. The generated
  DefaultInventoryEventsProducer does `headers.put(...)` (DefaultInventoryEventsProducer.java:59), so it would NPE in every
  real run. The in-memory producer hid it, and only T-11 (918bc58) caught and fixed it. It is fixed now, and the board
  carries the note to T-14, T-27 and T-28. Still, no service-level test can catch it: only a Kafka IT through the Default
  producer does.
- NOTE  T-10 InventoryApiIntegrationTest.java:84-111  testConfirmStockReservation_201 confirms ORD-001 (C-01, already
  CONFIRMED), so it exercises only the redelivery branch. The board's test data for T-10 names C-02 for the confirmed
  branch. On JPA, RESERVED to CONFIRMED is proven only by PlaceOrderFlowCompletedIT, plus InventoryServiceTest in memory.
  ORD-002 in this @Transactional IT would cover it.
- NOTE  T-11 PlaceOrderFlowCompletedIT  It proves the slice's catalog side end to end: reserve answers RESERVED and moves
  the counters, confirm answers CONFIRMED and moves the counters, and the event arrives on
  catalog-inventory.stock-reservation-confirmed.event.avro.v1 after commit, decoded by Confluent, with orderId,
  confirmedAt and items. Order dependence: it commits rows into the shared context's database (two ORD-FLOW-<uuid>
  reservations, SKU-002 97/3/0 -> 95/3/2, SKU-003 8/1/1 -> 7/1/2, one event_publication row). data.sql reloads only at
  context start. I read every IT: none asserts SKU-002 / SKU-003 counters, row counts or ORD-FLOW rows.
  InventoryApiIntegrationTest reserves SKU-002 x2, and 95 available is enough. So no current test depends on running
  before or after it (in this run it ran last). Later flow tests (T-17, T-18, T-22, T-24) must assert deltas, as this one
  does, or use skus it does not touch.
- NOTE  T-09 T-10  The tests never assert the reservationId of the event items (the mapper sets it).

STANDARDS AXIS
- NOTE  PlaceOrderFlowCompletedIT.java:141-150  It hardcodes bootstrap localhost:9092 and schema registry
  http://localhost:8081. The app reads them from KAFKA_BOOTSTRAP_SERVERS and SCHEMA_REGISTRY_URL (application.yml:44,47),
  and DockerComposeInitializer sets KAFKA_BOOTSTRAP_SERVERS to the mapped port when Testcontainers starts the stack. It
  works only because the compose file publishes fixed ports (overlay). Reading both from the Environment would follow the
  surrounding config.
- NOTE  InventoryServiceTest.java:39-189  Inline fully qualified names (java.util.List, java.util.stream.Collectors,
  events.avro.StockReservationConfirmed / ...Item) where the file uses wildcard imports. Spotless accepts it, but it reads
  unlike the generated tests next to it.
- NOTE  docs/tasks.md S3-S5  Flow tests T-13, T-17, T-18, T-22 and T-24 are named *Test (PlaceOrderFlowStockGoneTest,
  PlaceOrderFlowCancelledTest, ...). The pom sends *Test to Surefire and only *IT / *IntegrationTest to Failsafe. Any of
  them that need Kafka or PostgreSQL should be *IT, like PlaceOrderFlowCompletedIT. The orchestrator owns the board.
- NOTE  overlay Commands  The full suite took 337 s here (199.6 s of it was context start with compose startup), against
  the 217 s the overlay records.
- Otherwise the conventions are followed. The class keeps @Transactional, so the outbox row shares the command's
  transaction (ADR 0003). Timestamps come only from the injected Clock (no Instant.now in src/main). The in-memory
  service tests reload the fixtures per test. InventoryPosition @Version guards concurrent counter updates. ADR 0001 holds
  (ArchitectureTest green). The generated-once _201 tests now assert the outcome branch and `doesNotExist` for the other
  one, instead of the generated contradictory isNotEmpty on both.

PROPOSALS: none
NOT CHECKED: the ITs in another order (the suite ran once; order independence was confirmed by reading only). The HTTP
status reserveStock answers when it throws (T-07 duplicate order, short stock before T-12): WebExceptionsTranslator was
not exercised; a test POSTing ORD-002 to /reserve would settle it. Concurrent reserveStock for the same sku: covered by
@Version on paper, never tested. Compatibility with the real orders-checkout and payments services.
