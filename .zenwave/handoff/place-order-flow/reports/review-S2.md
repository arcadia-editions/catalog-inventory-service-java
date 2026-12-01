VERDICT: PASS
SLICE: S2   RANGE: a62fcf5..af9ed3f
REVIEWER: claude-code claude-opus-5-5 (implementer: claude-sonnet T-12 T-13)
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true (in .zenwave/work/review-S2) -> 44 tests, 39 passed, 5 failed, 0 flaky (one run)
  - Surefire 18 / 2 errors: InventoryBackofficeApiControllerTest.receiveStockTest, .adjustStockTest (T-27, T-28)
  - Failsafe 26 / 3 failures: InventoryBackofficeApiIntegrationTest.testCreateInventoryPosition_201 ($.availableQuantity null, T-26),
    .testReceiveStock_201 / .testAdjustStock_201 (404, T-27 / T-28)
  - All 5 are on the overlay's baseline list and owned by later tasks, the same 5 as review-S1. Every S0..S2 test passes:
    InventoryServiceTest (8, incl. reserveStockUnavailableTest), InventoryApiIntegrationTest (5, incl. testReserveStockUnavailable),
    PlaceOrderFlowStockGoneIT, PlaceOrderFlowCompletedIT, InventoryApiControllerTest, repository ITs, StreamBindingsIntegrationTest,
    ArchitectureTest. mvn spotless:check clean. Working tree clean after the run.
  - One Spring context for all IT classes ("Started InventoryApiIntegrationTest in 168.2 s", compose start included).
    PlaceOrderFlowStockGoneIT ran last, after PlaceOrderFlowCompletedIT.
BASELINE: untouched (no *.zfl, *.zdl, openapi/asyncapi, src/test/resources/data* in the range)

MODEL AXIS
- SHOULD FIX  T-13 PlaceOrderFlowStockGoneIT.java:66-68,104,127-129  The "no event published" assertion can pass even when an
  event is published. The consumer uses auto.offset.reset=latest and does one poll(2 s) before the POST. The broker keeps the
  default group.initial.rebalance.delay.ms (docker-compose.yml does not set it), so the new group is not assigned yet when the
  request runs. In this run the POST was at 14:33:08.03. The t13 consumer joined its group and reset to latest at 14:33:09.14-.156.
  Any event that the outbox sent in that ~1.1 s would have been skipped. The Javadoc (:33-35) claims more than the test proves.
  Fix: auto.offset.reset=earliest (the orderId is a fresh UUID, and eventSeen already filters by it), as PlaceOrderFlowCompletedIT
  does, or wait for the assignment before the POST. The task's own acceptance criteria are proven: UNAVAILABLE, no
  StockReservation row, counters unchanged as deltas. So this is not FIX FIRST.
- NOTE  T-12 InventoryServiceImpl.java:64-88  The behavior matches the model lines and ADR 0002 (confirmed by reading and by the
  tests). Lines are summed per sku before the check (G-10). An unknown sku counts as available 0 (G-09). A short sku goes into
  unavailableItems with sku, requestedQuantity and availableQuantity, in first-seen order. When anything is short, it returns
  before any reservation, counter change or event, with outcome UNAVAILABLE, `reserved` null and `unavailable.orderId` set
  (ZDL ReserveStockResult/StockUnavailableResult, domain-model.zdl:131-164). The order-already-reserved guard (T-07) still runs
  first. The OpenAPI answers 201 for both branches (openapi.yml:52-58), which matches. Nothing is out of scope. The S1 note
  (InventoryServiceImpl:68-74 throwing `TODO T-12`) is resolved.
- NOTE  T-12 InventoryServiceImpl.java:65-76  One StockUnavailableLine is created per sku, not per order line. When the same sku
  is on several lines, requestedQuantity is their sum. That fits ADR 0002 (availability against the sum), but the board says
  "every short line" and no test covers a short sku split over two lines. A ZFL/ZDL comment, or a test with SKU-005 x1 + x1,
  would settle what the client should expect.
- NOTE  T-12 InventoryServiceTest.java:88-122  The service test does not assert that no event reached the in-memory producer on
  UNAVAILABLE. Today it holds by construction (early return before any producer call).
- NOTE  T-13 PlaceOrderFlowStockGoneIT  This is the slice's `end stockGone`, catalog side. The rest of the path
  (StockUnavailable, sendStockUnavailableNotification) belongs to orders-checkout and notifications, and is not in this repo.
  The test commits nothing: UNAVAILABLE writes no row, so it leaves no order dependence. It asserts SKU-004 counters as deltas.

STANDARDS AXIS
- NOTE  PlaceOrderFlowStockGoneIT.java:127,132  It follows the S1 board note. It is named *IT, uses a fresh orderId and
  asserts counters as deltas. It reads KAFKA_BOOTSTRAP_SERVERS and SCHEMA_REGISTRY_URL from the Environment, and the registry
  fallback http://localhost:8081 mirrors application.yml:47. PlaceOrderFlowCompletedIT.java:142 still hardcodes localhost:9092
  (S1 NOTE, not in this range), so the two flow tests now differ. Aligning S1's test belongs with a later flow-test task.
- NOTE  InventoryServiceTest.java:93-118  More inline java.util.List FQNs where the file uses wildcard imports (same as S1 NOTE).
- NOTE  InventoryApiIntegrationTest.java:56-102  testReserveStockUnavailable does not assert the content-type header, which
  testReserveStock_201 next to it does. It also does not assert SKU-099 requestedQuantity. Minor.
- Otherwise the conventions are followed. The code is in the generated-once service. It keeps @Transactional and the Clock is
  untouched. ADR 0001 holds (ArchitectureTest green). No generated file was edited. The commits carry AI-Agent / AI-Model /
  AI-Orchestrator trailers, unsigned, on afk/place-order-flow. Only the orchestrator's chore commits touch docs/tasks.md.

PROPOSALS: none
NOT CHECKED: a mutation run (an event emitted on the UNAVAILABLE path) to show the T-13 negative check is blind. It is
  inferred from the log timestamps, not executed. Exact wall-clock duration of the suite (not measured; context start
  168 s). The orders-checkout side of stockGone (StockUnavailable, notification). Concurrent reserveStock on the same sku.
  On the board, T-13 is still [/] at af9ed3f (orchestrator's to close).
