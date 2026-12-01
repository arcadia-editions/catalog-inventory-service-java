VERDICT: PASS
SLICE: S4   RANGE: 3770d24..c489d26
REVIEWER: claude-opus (T-19, T-21 by claude-opus: judged on the code, not the reports)
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true, in .zenwave/work/review-S4
  - run 1 (17:55) and run 2 (18:05), full command: surefire 36 tests, 0 failures, 2 errors
    (InventoryBackofficeApiControllerTest.receiveStockTest and .adjustStockTest, "Field quantity ... not set": T-27, T-28).
    Failsafe: all 34 errored at context load. Cause: "Bind for 0.0.0.0:2181 / :::5432 / 0.0.0.0:9092 failed: port is
    already allocated". Another worker's compose stack held the ports
    (fulfillment-shipping-service-java/.zenwave/work/T-12, per docker events). docker ps was empty when each run
    started. I did not touch that stack. This is an environment failure, not a code one.
  - run 3 (18:12-18:27), integration tests only, started after two free-port checks 30 s apart:
    mvn -q verify -Dmaven.test.failure.ignore=true -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false
    → failsafe 34 tests, 3 failures, 0 errors, all owned by later tasks: InventoryBackofficeApiIntegrationTest
    testAdjustStock_201 / testReceiveStock_201 (404, T-28 / T-27), testCreateInventoryPosition_201 ($.availableQuantity
    null, T-26). Everything S0..S4 should fix passes, including PlaceOrderFlowReservationExpiredIT (26.9 s),
    StockReservationRepositoryIntegrationTest (7/7, with the new query test), PlaceOrderFlowCancelledIT (4/4),
    TransactionalOutboxIntegrationTest (2/2). Nothing flaky.
  - Order of the IT classes in run 3: InventoryApi, InventoryBackofficeApi, InventoryPositionRepository,
    StockReservationRepository, StreamBindings, PlaceOrderFlowCancelled, PlaceOrderFlowCompleted,
    PlaceOrderFlowReservationExpired, PlaceOrderFlowStockGone, TransactionalOutbox.
BASELINE: untouched (git diff --stat 3770d24..c489d26 -- '*.zfl' '*.zdl' '*openapi*.yml' '*asyncapi*.yml'
  'src/test/resources/data*' is empty; the ZFL/ZDL live in sibling repositories, which are not touched).

MODEL AXIS
- NOTE  T-20 InventoryServiceImpl.java:170-209  expireReservation matches zfl:280-297 and zdl:105-107, 181-189. It
  loads by orderId and keeps only the RESERVED lines. With none RESERVED (late fire) it does not call payments, changes
  nothing and emits nothing. PaymentStartedResult changes nothing. NoPaymentResult sets RELEASED,
  RESERVATION_EXPIRED and releasedAt from the Clock, moves the counters per ADR 0002 (available+q, reserved-q),
  persists, and emits one StockReleased per order with headers. The tests assert fixture values (C-11, C-03, C-06,
  C-01) and do not recompute them the way the code does. Correct.
- NOTE  T-21 ReservationExpiredScheduler.java  Same shape as the modulith's scheduler, with a JPQL query
  (StockReservationRepository.java:19-24, in-memory twin, repository IT) instead of findAll. The Clock is injected,
  `expiresAt <= now`, one call per order through the transactional InventoryService proxy, and one failing order is
  logged and does not stop the others (tested). Enabled/disabled works through
  arcadia.timers.reservation-expired-event-v1.enabled (false in application-test.yml). No test runs the @Scheduled
  path itself (onTimer with enabled=true, and @EnableScheduling from AsyncConfiguration @Profile("!testdev & !testprod")).
  Every test calls expireDueReservations() directly. I confirmed the wiring by reading only.
- NOTE  T-22 PlaceOrderFlowReservationExpiredIT.java:96-125  The board line says "the timer releases C-11". The IT
  instead reserves two orders of its own and moves their expiresAt to 09:00. Every other order, C-11 included, gets
  STARTED, so the tick leaves it alone. This is the right call: it does not consume an approved fixture that
  StockReservationRepositoryIntegrationTest asserts on (review-S3 note). The NO_PAYMENT release of C-11 itself is
  proved in memory only (ReservationExpiredSchedulerTest, InventoryServiceTest#expireReservationTest). C-02 not being
  due is proved by the deadline (`fired` excludes ORD-002 under the fixed test Clock), not by the double.
- NOTE  T-22 PlaceOrderFlowReservationExpiredIT.java:160-164  The cleanup tick (STUB.reset, second
  expireDueReservations) is not in the finally block. If an assertion fails before it, two RESERVED rows with
  expiresAt 09:00 stay committed. On a reused database (a local compose stack) that then breaks the exact list
  StockReservationRepositoryIntegrationTest#findDistinctOrderIdsByStatusAndExpiresAtLessThanEqualTest expects.
  Moving the cleanup into finally would make it robust.
- NOTE  T-20/T-21  An order whose payment STARTED stays RESERVED past its deadline. getPaymentStatus is then called
  again on every tick (30 s) until confirm or release moves the order out (grill G-06). Payment stuck in
  AUTHORIZATION_REQUESTED means polling forever. The model says nothing about this and the modulith behaves the same,
  so I wrote no proposal.

STANDARDS AXIS
- SHOULD FIX  config/PaymentsProcessingClientConfiguration.java:23-31  The REST client is built with the static
  RestClient.builder() and has no connect or read timeout. It is not Boot's configured builder, so no
  spring.http.client* settings apply either. getPaymentStatus runs inside the @Transactional expireReservation, on the
  scheduler thread (Boot's default scheduler has 1 thread). A payments service that hangs instead of refusing would
  block the tick, and every other @Scheduled task, and hold a DB connection and transaction open. Grill G-19 counts
  on an outage throwing so the next tick retries, and a hang never throws. Set explicit timeouts through
  properties next to arcadia.clients.payments-processing.*.
- SHOULD FIX  PlaceOrderFlowReservationExpiredIT.java:66-75  The nested @TestConfiguration @Primary payments double
  creates a second Spring context in the failsafe JVM. Before S4 there was one: every IT has the same annotations.
  Confirmed in the run-3 log:
  (a) Both contexts stay alive (context cache) with consumers in group catalog_inventory. After the second context
      started (18:26:03), the four payment topics (one partition each) were reassigned at 18:26:13, 18:26:25 and
      18:26:30. So a payment message from PlaceOrderFlowCancelledIT can be consumed by the ReservationExpiredIT
      context. Today that is harmless: same releaseStock, same database, same fixed Clock, and its outbox publishes to
      the same topic. In this run CancelledIT also ran before it. But Failsafe runOrder=filesystem is alphabetical only
      on NTFS, so on Linux/CI the order can change. A rebalance during a CancelledIT wait adds latency, and any future
      assertion local to one context (in-memory captures, spies) would break.
  (b) DockerComposeInitializer.java:60-80 applies DATASOURCE_URL / KAFKA_BOOTSTRAP_SERVERS only to the context that
      starts the containers. The first context got ambassador ports localhost:33032/33033. The second logged "already
      running from TestContainers. Skipping..." and fell back to application-test.yml localhost:5432/9092. That works
      only because docker-compose.yml publishes fixed host ports.
  (c) With republish-outstanding-events-on-restart: true, starting the second context republishes any incomplete
      event_publication rows the first one left. None showed up in this run (UNCONFIRMED: a slow outbox at that
      moment would settle it).
  Fix: keep one context. Make the payments double a test-profile bean shared by all ITs (a static stub that answers
  STARTED unless a test registers an orderId). At least add @DirtiesContext(classMode = AFTER_CLASS) so the extra
  context closes and leaves the group.
- SHOULD FIX  docs/backlog/http-clients.md, docs/zenwave-sdd-overlay.md  Neither document was updated for T-19.
  The backlog doc still prescribes inputSpec from refs/heads/main, package ${basePackage}.clients.payments, an adapter
  in `adapters`, MapStruct, and "Blocked on the contract: paths: {}". The code uses payments service-all 0.2.0 from
  the classpath and `infrastructure.payments.client`, and explains why only in a pom.xml:39 comment (ArchitectureTest
  lets Infrastructure reach only CoreOutbound/Models/Utils). The overlay says "no other context's package is needed".
  That is now false: pom.xml:37 and pom.xml:370-374 add com.arcadiaeditions.payments.payment-processing.payments-processing:service-all:0.2.0
  as a plugin dependency. The overlay also does not list it, the generated client package, or the
  arcadia.timers.* properties.
- NOTE  core/application/ReservationExpiredScheduler.java  A driving trigger (Spring @Scheduled/@Value) sits in
  core.application. ArchitectureTest allows nothing else without a new inbound query: Adapters may not reach
  CoreOutbound, and Infrastructure may not reach CoreInbound. ArchUnit passes. The modulith keeps it in an interface
  layer. Worth one overlay line so the next timer goes to the same place.
- NOTE  InventoryServiceImpl.java:186-208 vs 146-166  expireReservation repeats the RESERVED branch of releaseStock:
  the per-sku counter loop, setting RELEASED with releasedAt and reason, saveAll, and StockReleased with headers. One
  private release(orderId, lines, reason) would remove the duplication.
- NOTE  InventoryServiceTest.java:242-300 (PaymentsProcessingClientStub fully qualified 3 times),
  StockReservationRepository.java:22-23 (@org.springframework.data.repository.query.Param inline): the files next
  to them use imports.
- NOTE  PaymentsProcessingClientStubTest only tests the test double, which is what the board's `tests:` line names.
  The real proof of T-19 is PaymentsProcessingClientAdapterTest: MockRestServiceServer against the 0.2.0 contract
  (POST /payments/status, 201, NO_PAYMENT/STARTED, a 5xx is a technical failure). Good, and it goes beyond the task.
- OK  pom.xml:404-437  The second openapi-generator execution, generate-payments-processing-client, reads the
  released payments service-all 0.2.0 from the classpath, not main. It uses spring-http-interface,
  FILTER=operationId:getPaymentStatus, DTO suffix, generateSupportingFiles false. The jar resolves from the github
  repository. The 0.2.0 openapi.yml differs from 0.2.2 only in info.version. The generated package matches the
  imports in the adapter and configuration.

PROPOSALS: none
NOT CHECKED:
- A real call against a running payments-processing service. The adapter is tested only with MockRestServiceServer.
- The scheduler firing in a running application (property binding, @EnableScheduling active in the default profile).
- IT class order on Linux/CI. The stealing in (a) above is shown by the rebalance logs, not by a failing run.
- mvn spotless:check, which I did not run in the read-only checkout. The implementers report it passes.
- GLOSSARY.md: the overlay and AGENTS.md point at it, but it is not in the repository. This predates S4.
- Environment, for the orchestrator: AFK workers of other repositories (fulfillment-shipping T-12) start compose
  stacks on the same fixed ports 5432/9092/2181/8081 while this suite runs. Checking docker ps before the run is not
  enough, because the stack starts during surefire. The whole failsafe run then errors at context load. Serialize IT
  runs across repositories (a lock), or give each repository its own ports.
