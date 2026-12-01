VERDICT: FIX
  No FIX FIRST code finding. FIX only because the integration suite could not be verified (environment, see SUITE) and
  there are 2 SHOULD FIX on T-24 and 1 partial from review-S4. If the orchestrator reruns the ITs on free ports and they
  come out green except T-26..T-28, the slice can be judged PASS without code changes.
SLICE: S5   RANGE: c489d26..edf7453
REVIEWER: claude-opus (T-23, T-24, T-33, T-34 by claude-sonnet: judged on the code, not the reports). T-26 (S6) is
  also in the range. It is not reviewed here, beyond noting that it touches no baseline file.
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true, in .zenwave/work/review-S5 at edf7453
  - Surefire (3 runs, the same each time): 41 tests, 0 failures, 2 errors. The errors are
    InventoryBackofficeApiControllerTest.receiveStockTest / adjustStockTest, owned by T-27 / T-28 (expected).
    InventoryServiceTest 15/15, PaymentsProcessingClientAdapterTest 5/5 (with the new timeout tests),
    InventoryBackofficeServiceTest 4/4, ArchitectureTest 2/2.
  - Failsafe: NOT VERIFIED. All 35 ITs errored at context load in each of 4 runs: full command at 21:01, 21:10 and 21:24,
    then ITs only (-Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false) at 21:30. Each time the cause was
    ContainerLaunchException "Bind for 0.0.0.0:5432 / 0.0.0.0:2181 failed: port is already allocated". The ports
    belonged to fulfillment-shipping-service-java/.zenwave/work/T-15/docker-compose.yml, which brought its stack up
    again with a new project name each time (u8bl8qhuq8he, 9plkt7a8jtph, ifcmfytxy35f, nrjji9bsvpgs). Before every
    run, docker ps showed the ports free twice, 30 s apart. That stack is not mine and I did not touch it. This is a
    port race, not a code finding. The rerun budget (3) is used up.
  - One Spring context for the ITs: confirmed indirectly from the failed run 4. Spring loaded the context once
    (InventoryApiIntegrationTest). Every other IT class, PlaceOrderFlowReservationExpiredIT and
    PlaceOrderFlowLateAuthorizationIT included, got "ApplicationContext failure threshold (1) exceeded: skipping
    repeated attempt". So all 10 IT classes resolve to the same context cache key. In S4 the ReservationExpiredIT key
    was different. A started context (Kafka group rebalances) was not observed.
BASELINE: untouched. `git diff --stat c489d26..edf7453 -- '*.zfl' '*.zdl' '*openapi*.yml' '*asyncapi*.yml'
  'src/test/resources/data*'` is empty.

REVIEW-S4 FIX ROUND
- SHOULD FIX 1 (payments client timeouts): resolved. config/PaymentsProcessingClientConfiguration.java:22-44 adds
  connectTimeout / readTimeout (Duration) to the properties record, defaulting to 2 s / 5 s in the compact
  constructor. They are wired through JdkClientHttpRequestFactory(HttpClient.connectTimeout) and setReadTimeout.
  application.yml:107-108 sets PAYMENTS_PROCESSING_CONNECT_TIMEOUT / _READ_TIMEOUT with defaults PT2S / PT5S.
  PaymentsProcessingClientAdapterTest:76-100 covers a hanging socket and the defaults (see NOTE below).
- SHOULD FIX 2 (second IT context): resolved. The nested @TestConfiguration is gone from
  PlaceOrderFlowReservationExpiredIT. config/TestPaymentsProcessingClientConfiguration.java is a
  @Profile("test") @Configuration found by component scan, so every IT has the same annotations. The single cache key
  is shown in the failsafe log (SUITE).
- SHOULD FIX 3 (docs): partial. docs/backlog/http-clients.md is rewritten to match what T-19/T-33 built (0.2.0 from the
  classpath, infrastructure.payments.client, the ArchitectureTest reason, the timeouts and their env vars).
  docs/zenwave-sdd-overlay.md is unchanged. Line 33-34 still says "no other context's package is needed". It does not
  list the payments-processing service-all 0.2.0 plugin dependency (pom.xml:37, 370-374), the generated client
  package, the arcadia.timers.* properties, or where a timer lives (S4 NOTE). The board task T-33 narrowed the fix to
  http-clients.md only, so the implementer did what was asked. The gap stays open.

MODEL AXIS
- OK  T-23 InventoryServiceImpl.java:211-249  This matches zfl:166-176 and zdl:109-129 ("NOT_HELD when some line is
  no longer RESERVED", "Nothing is confirmed"). The order of the checks is right:
  1. no lines → NOT_HELD (ADR 0002);
  2. all CONFIRMED → CONFIRMED with the stored confirmedAt and no event (redelivery, C-01 still covered by
     confirmStockReservationRedeliveryTest);
  3. any line not RESERVED → NOT_HELD, no mutation, no event;
  4. otherwise confirm.
  A RELEASED order (C-05) therefore answers NOT_HELD, not an exception. Tests use fixture values (ORD-005 RELEASED;
  SKU-002 97/3/0 unchanged) plus a mixed order (one line of ORD-002 RELEASED). The guard on the following line,
  StockReservationTransitions::ensureCanConfirmStockReservation, can no longer fail. That is harmless.
- SHOULD FIX  T-24 PlaceOrderFlowLateAuthorizationIT.java:93-99  The test fakes the timer release. It reserves SKU-003
  x1 through the API (ADR 0002: available -1, reserved +1), then sets the line to RELEASED / RESERVATION_EXPIRED with
  repository.saveAll, and never gives the quantity back.
  (a) The slice path (ReservationExpired > expireReservation[NoPaymentResult] > StockReleased > ... > PaymentAuthorized
      after expiry > confirm NOT_HELD) is not driven. Its first step is replaced by a row edit.
  (b) Every run leaves SKU-003 with reservedQuantity +1 and no RESERVED line behind it. This breaks the counter
      invariant of ADR 0002 / data.sql A-02 in the shared database. On a reused compose database SKU-003 (8 available)
      runs out after a few runs, and reserve then answers UNAVAILABLE for this IT and for ReservationExpiredIT. Any IT
      that asserts absolute SKU-003 counters becomes order-dependent (Failsafe order is filesystem order).
  Fix: T-34 now makes the real path easy. Call payments.control(orderId) (NO_PAYMENT), move expiresAt earlier as
  ReservationExpiredIT does, and call ReservationExpiredScheduler.expireDueReservations(). That releases through
  expireReservation and keeps the counters consistent.
- SHOULD FIX  T-24 PlaceOrderFlowLateAuthorizationIT.java:113-114, 122-123  "No change" (zfl:166-176 NOT_HELD, zfl:259-260
  no-op release) is checked only on the reservation line, not on the counters. The board note asks for "counters as
  deltas". The class javadoc says "counters are not asserted", while the sibling ITs (CancelledIT:85-117,
  ReservationExpiredIT) assert assertDelta after each step. A NOT_HELD or no-op release that moved reserved/sold would
  pass this test. Add the same counters()/assertDelta(before, now, 0, 0, 0) after the confirm and after PaymentVoidFailed.
- NOTE  T-24 PlaceOrderFlowLateAuthorizationIT.java:116-123  The no-op release is proven only by silence: no StockReleased
  for the order within 15 s. Nothing shows that the PaymentVoidFailed message was consumed. If the listener were not
  assigned, or the topic name were wrong, the test would still pass. CancelledIT avoids this by observing a first
  positive release before its negative redelivery check. Worth adding a positive signal, for example the consumer
  group's committed offset on payment-void-failed (AdminClient), or a control order sent after it that does release.
- NOTE  T-24  Using a fresh orderId with the C-05 shape instead of ORD-005 is consistent with the "fresh orderIds" rule
  (review-S1). With the timer path from the SHOULD FIX above, C-05 itself would not be touched.
- OK  T-34 config/TestPaymentsProcessingClientConfiguration.java  Orders a test has not registered answer STARTED
  (AUTHORIZATION_REQUESTED), so a direct expireDueReservations() from any IT leaves C-11 and other ITs' leftover
  RESERVED rows alone. The scheduler is off in application-test.yml. Registered orders are answered by the in-memory
  stub (NO_PAYMENT, or STARTED via givenPaymentStarted). Thread safety: the `controlled` set is a ConcurrentHashMap
  key set and every stub access is synchronized on the stub. Only the test thread calls getPaymentStatus (the
  scheduler is off), so this is more than enough. reset() is in the finally block of ReservationExpiredIT:148-150.
- NOTE  T-22/T-34 PlaceOrderFlowReservationExpiredIT.java:143-147  The S4 NOTE is still open: the cleanup tick that
  releases the second order is not in finally. If an assertion fails before it, that order stays RESERVED with
  expiresAt 09:00 and is committed. After finally → payments.reset() it answers STARTED, so later ticks never release it.

STANDARDS AXIS
- SHOULD FIX  docs/zenwave-sdd-overlay.md:31-36, 110-123  review-S4 SHOULD FIX 3 is only partly done (see above). The
  overlay is the document AGENTS.md sends every agent to. It still says no other context's package is needed and
  does not mention the payments client or the timer properties.
- NOTE  PaymentsProcessingClientAdapterTest.java:77-93  assertThrows(Exception.class) also passes when the connection
  is refused (for example, if "localhost" resolves to an address the ServerSocket(0) did not bind). The test would then
  not prove the read timeout. Asserting ResourceAccessException with an HttpTimeoutException cause, or an elapsed time
  of at least the read timeout, would pin it down.
- NOTE  config/PaymentsProcessingClientConfiguration.java:26-29  Defaults sit in a compact constructor and again in
  application.yml (PT2S/PT5S). Both agree. Boot's @DefaultValue on the record components is the more usual form.
- NOTE  PlaceOrderFlowLateAuthorizationIT.java:146  assertTrue(!ours, ...) instead of assertFalse. The helper also
  repeats the assertNoStockReleased helpers of CancelledIT / ReservationExpiredIT (the fourth copy of the Kafka consumer
  and producer factory). This copying predates S5, but it keeps growing.
- NOTE  PlaceOrderFlowLateAuthorizationIT.java:158, 168 (and every sibling IT)  The schema registry URL falls back to a
  hard-coded http://localhost:8081 when SCHEMA_REGISTRY_URL is not set. DockerComposeInitializer.java:41 exports only
  KAFKA_BOOTSTRAP_SERVERS (and the datasource), so the fallback is always taken. This is the same as every existing IT
  and works only because of the fixed compose port. The board note for T-24 asks for no hard-coded registry URL.
- OK  TestPaymentsProcessingClientConfiguration sits in test `config` next to the other test configs, under the test
  profile. The in-memory ServicesInMemoryConfig keeps its own stub, so the vertical tests are unaffected.

PROPOSALS: none
NOT CHECKED:
- The whole failsafe suite (35 ITs), including PlaceOrderFlowLateAuthorizationIT, PlaceOrderFlowReservationExpiredIT
  and PlaceOrderFlowCancelledIT after T-34, and whether anything is flaky. They could not start because of the port
  race (SUITE). To settle it, rerun mvn -q verify -Dmaven.test.failure.ignore=true (or ITs only) while no other
  repository's compose stack holds 5432/9092/8081/2181. Expected failures: T-26..T-28 (InventoryBackofficeApi*).
- In a started context: no consumer-group rebalance from a second context. The single cache key is shown only by the
  failure log.
- A real payments-processing service hanging: shown only by the ServerSocket test.
- mvn spotless:check (read-only checkout).
- T-26 (S6) in this range: not reviewed.
- Environment, for the orchestrator (again, as in review-S4): fulfillment-shipping-service-java T-15 brings its compose
  stack up on the same fixed ports again and again, within seconds of the ports being free. Waiting is not enough. IT
  runs need serializing across repositories (a lock), or each repository needs its own ports.
