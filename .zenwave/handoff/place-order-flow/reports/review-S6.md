VERDICT: PASS
SLICE: S6   RANGE: 6324da7..70a3fcb
REVIEWER: claude-opus (implementers: claude-sonnet T-26/T-27/T-28, grok T-38)
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true (checkout .zenwave/work/review-S6 at 70a3fcb)
  run 1 → FAILED, infra: 44 unit tests passed; all 35 ITs errored, one context load failure
    `ContainerLaunchException: Timed out waiting for URL to be accessible (http://localhost:8281/subjects should return HTTP [200])`,
    preceded by `HttpWaitStrategy: IllegalStateException: Target port 8281 is not exposed`; then 3 min of connection refused.
    No test code was reached. While it ran, another project's stack (host ports 8481/9492/5832/2581) and its
    Testcontainers were up on the same Docker; Docker took 57 s to start the compose helper container.
  run 2 (rerun once, ports free, no other containers) → PASSED: 44 unit tests (12 classes), 35 ITs (11 classes),
    0 failures, 0 errors, 0 skipped; 349 s. One Spring context for the ITs (one Spring Boot banner in the log).
  → reported as FLAKY (environment). The cause (Docker contention vs. something in the stack) is UNCONFIRMED; another
    failure while no other stack runs would settle it.
  mvn -q spotless:check → clean. Working tree clean after both runs.
BASELINE: untouched (no *.zfl, *.zdl, openapi/asyncapi, src/test/resources/data* in the range)

MODEL AXIS
Confirmed by reading and by the green run:
- ADR 0002 rules are checked in InventoryBackofficeServiceImpl: duplicate sku :54-57 (findBySku before save, no
  counters touched), unknown sku :71-73 and :89-91 (orElseThrow), below 0 :92-97 (checked before mutating, nothing
  saved, no event). Each rule has a service test asserting no event and unchanged counters.
- createInventoryPosition: available = initialQuantity, reserved/sold 0; no event (the ZDL declares none, so no
  InventoryPositionCreated is correct).
- StockReceived / StockAdjusted carry every ZDL field (zdl:271-293): the generated EventsMapperImpl sets sku, the three
  counters from the saved position, quantity / quantityDelta, reason, reference and receivedAt / adjustedAt from
  clock.instant(). InventoryBackofficeServiceTest asserts every field against TestClock.NOW.
- Producers get headers objects: `new InventoryBackofficeEventsProducer.StockReceivedHeaders()` /
  `StockAdjustedHeaders()` (:80, :104). The _201 API ITs go through the Default producer and pass.
- The controller takes the sku from the path (InventoryBackofficeApiController.java:66, :76).
- Out of scope: nothing found.

- NOTE  T-26/T-27/T-28 InventoryBackofficeServiceImpl.java:56,73,91,95  What a client sees: all three rules throw
  IllegalStateException. WebExceptionsTranslator (ResponseEntityExceptionHandler) does not map it, so duplicate sku,
  unknown sku and below 0 all come back as HTTP 500. The openapi declares only 201 and 400 for these operations.
  This matches ADR 0002 ("throws, as generated, no special answers") and T-07 (InventoryServiceImpl.java:66). It is
  not a code defect. If the person wants 404/409/422, the contract and the ADR change first. The 500 is confirmed by
  reading only: no test calls these error paths over HTTP.
- NOTE  T-27/T-26 (models)  Nothing guards receiveStock.quantity <= 0 or createInventoryPosition.initialQuantity < 0
  (ZDL zdl:231-241, openapi has no `minimum`). receiveStock with quantity -100 on SKU-001 would take
  availableQuantity to -91 with no error, which gets around the ADR 0002 rule that adjustStock may not go below 0.
  The models and the ADR do not cover this, so it is a model question, not a code finding. Proposal suggested, not
  written (this review is read-only except this report).
- NOTE  T-27 InventoryBackofficeApiController.java:66  The contract requires `sku` in the body as well as the path. The
  body sku is silently ignored. The receive tests (controller and IT) send the same sku in both, so no receive test
  proves the path wins. adjustStockTest (controller, no body sku) does prove it for adjust.
- NOTE  T-27/T-28 InventoryBackofficeApiIntegrationTest.java:78-113,148-180  The _201 ITs assert only `isNotEmpty` on
  the response, not the counters, and no IT checks StockReceived / StockAdjusted on Kafka through the outbox. The
  service tests cover the values with the in-memory producer. This is enough for the board's `tests:`; flagged as
  thin coverage only.

STANDARDS AXIS
- SHOULD FIX  InventoryBackofficeServiceTest.java:58,98,141,157  `assertThrows(RuntimeException.class, ...)` would
  also pass on an NPE or any other bug. The neighbouring InventoryServiceTest.java:131 asserts
  `IllegalStateException.class` for the same kind of rule (T-07). Assert IllegalStateException.
- SHOULD FIX  docs/zenwave-sdd-overlay.md:107,109,115  Stale failing list: it still says adjust stock (T-28) fails
  ("Still failing: T-28", ".adjustStockTest ... still T-28", "adjust still T-28"). T-28 is merged in this range, and
  adjustStockTest and testAdjustStock_201 pass. T-38 ran in parallel with T-28 and wrote what the board said at the
  time. Full-suite duration of this review: 349 s (2026-11-30).
- NOTE  InventoryBackofficeServiceImpl.java:28  `inventoryBackofficeServiceMapper` is now unused: all three methods
  stopped using it. Dead field in a generated-once file.
- NOTE  StreamBindingsIntegrationTest.java:83-85 (T-38)  The expected value is read from the same `SCHEMA_REGISTRY_URL`
  the property resolves from, so under Testcontainers it is a tautology. It only fails when the stack is reused and
  the application-test.yml line is missing, which is the case T-38 was for. A fixed value cannot replace it (the
  Testcontainers port is random), so this is acceptable. Left as a note.
- Commits: T-26/T-27/T-28/T-38 have AI-Agent, AI-Model, AI-Orchestrator trailers and are unsigned (AGENTS.md).
  Formatting clean.

PROPOSALS: none written (read-only). Suggested: positive receiveStock.quantity / non-negative initialQuantity
  (model NOTE above), and, if wanted, 4xx answers for the ADR 0002 errors in the contract.
NOT CHECKED: root cause of the run-1 container timeout (environment). The HTTP status for the ADR 0002 errors was
  inferred from code; no request was made. Model lines checked against the sibling working copy
  ../catalog-inventory-api/domain-model.zdl, not the packaged service-all 0.2.1 jar.
