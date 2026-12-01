VERDICT: PASS
SLICE: S1 (round 2, T-42 only)   RANGE: d5c65c5..d8e3c2f (merge T-42; branch commit 53ecfa2), checkout ef70c7c (+ board commit ef70c7c, docs/tasks.md only)
REVIEWER: claude-code claude-opus-5-5 (implementer: grok grok-4.7)
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true (in .zenwave/work/review-S1b) -> 85 tests, 85 passed, 0 failed, 0 errors, 0 skipped, 0 flaky (one run, 358 s, exit 0)
  - Surefire 44/44: InventoryServiceTest 15, InventoryBackofficeServiceTest 7, PaymentsProcessingClientAdapterTest 5,
    PaymentsProcessingClientStubTest 4, InventoryBackofficeApiControllerTest 3, InventoryApiControllerTest 2, ArchitectureTest 2,
    ReservationExpiredSchedulerTest 2, Payment{Declined,RetryExhausted,Voided,VoidFailed}ConsumerServiceTest 1 each.
  - Failsafe 41/41 (failsafe-summary.xml: completed 41, errors 0, failures 0): InventoryApiIntegrationTest 7 (incl. the new
    testReserveStockEmptyItems_400, testReserveStockQuantityZero_400), InventoryBackofficeApiIntegrationTest 6,
    InventoryPositionRepositoryIntegrationTest 6, StockReservationRepositoryIntegrationTest 7, PaymentConsumersRetryDlqIT 4,
    PlaceOrderFlowCancelledIT 4, TransactionalOutboxIntegrationTest 2, StreamBindingsIntegrationTest 1, PlaceOrderFlowCompletedIT 1,
    PlaceOrderFlowLateAuthorizationIT 1, PlaceOrderFlowReservationExpiredIT 1, PlaceOrderFlowStockGoneIT 1.
  - One Spring context for all 12 IT classes: exactly one "Started ... in" line in the log (InventoryApiIntegrationTest, 120.956 s,
    compose startup included).
  - Ports 5632/9292/8281/2381 free before the run (only another project's t-01 stack on 5932/9592/8581/2681, left alone) and free after.
  - mvn spotless:check: exit 0. Working tree clean after the run.
BASELINE: untouched (git diff --stat d5c65c5..HEAD on *.zfl, *.zdl, *openapi*.yml, *asyncapi*.yml, src/test/resources/data*: empty)

ROUND 1 FINDINGS
- Round 1 was PASS (reports/review-S1.md). Its NOTEs were not in T-42's scope and are not re-judged. Later slices own them
  (T-12, T-23 and the rest), and the exit check confirms they are covered.

MODEL AXIS
- NOTE  T-42 InventoryApiIntegrationTest.java:150-210  This covers ZDL:84-90 (`items ... required minlength(1)`, `quantity ... min(1)`)
  and openapi.yml:174 (minItems 1) / :339 (minimum 1). The generated DTOs enforce both: ReserveStockInputDTO#getItems
  `@NotNull @Valid @Size(min = 1)`, ReserveStockItemInputDTO#getQuantity `@NotNull @Min(value = 1)`. In the run, each new test logs only
  its own two inventory_position selects and one stock_reservation select. No service query and no insert follow, so validation
  rejects the body before reserveStock. Exit-check MISSING 1 is closed.
- NOTE  T-42 InventoryApiIntegrationTest.java:170-174, :205-209  The 400 status is the assertion that decides the result. Without the
  validation, empty items would reach reserveStock, store no row, move no counter and answer 201. Quantity 0 would store a RESERVED row
  with quantity 0 and move counters by 0. So "counters unchanged" proves nothing in either case, and "no row" proves something only for
  quantity 0. The tests are still correct. Neither test asserts which field failed; the existing testReserveStock_400 does not either.
- NOTE  T-42 InventoryServiceImpl.java:31 (removed)  The unused `inventoryServiceMapper` field is gone, and nothing in src references
  InventoryServiceMapper any more. The import is the `mappers.*` wildcard and is still needed for EventsMapper. The mapper class stays
  (dead generated-once code, as the backoffice one did after T-40). The single-arg `EventsMapper.asStockReleased(StockReservation)`
  is also still there. The exit check listed it as optional cleanup, and it was not in T-42's board scope.
- Nothing out of scope: no field, endpoint, event or behavior added. src/main changes only by deleting the field.

STANDARDS AXIS
- NOTE  InventoryApiIntegrationTest.java:152, :184  `@Transactional(propagation = NOT_SUPPORTED)` overrides the rollback
  transaction of BaseWebTestClientTest. The other five tests of the class keep it. A rolled-back test would see the same rows and
  counters (MockMvc runs on the same thread, and auto-flush happens before findByOrderId), so the override is not needed. It does no
  harm: the orderIds are fresh (ORD-EMPTY-/ORD-QTY0-<uuid>), the 400 path commits nothing, and the Javadoc says why. It reads like the
  flow ITs, which run without a transaction and assert deltas.
- NOTE  InventoryApiIntegrationTest.java:212-221  `counters(String)` is the sixth copy of the same helper (PlaceOrderFlow{Completed,
  StockGone,Cancelled,LateAuthorization,ReservationExpired}IT), and `assertUnchanged` is `assertDelta(..., 0, 0, 0)`. Each test file
  keeps its own copy, so this is consistent. A shared test helper would remove the duplication.
- Otherwise the conventions hold. The requests are text blocks POSTed with webTestClient like the neighbouring _400 test. The test
  names match the board's `tests:`. Imports are explicit for the new types. The commits carry the AI-Agent / AI-Model / AI-Orchestrator
  trailers and are unsigned (53ecfa2, d8e3c2f; board commit ef70c7c by the orchestrator). Spotless is clean. ADR 0001 holds
  (ArchitectureTest green).

PROPOSALS: none
NOT CHECKED: the 400 response body (problem detail and field name), because no test asserts it. The ITs in another order (one run
only). The run took 358 s: the overlay's "about 11-12 min (review-S7)" was not reached this time, with 121 s of context start
including compose.
