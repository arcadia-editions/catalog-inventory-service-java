VERDICT: PASS
  No FIX FIRST. The suite is green apart from the expected T-28 failures. The baseline is untouched. One SHOULD FIX on
  T-37 is a one-line gap in application-test.yml, and it matters only when the test stack is already running (see
  below). It can go to the next fix batch and does not block the slice.
SLICE: S5   RANGE: c489d26..9e463e0 (fix round 2; fix tasks T-35, T-36, T-37; T-26, T-27 of S6 also in range)
REVIEWER: claude-opus (T-23, T-24, T-33, T-34, T-35, T-37 by claude-sonnet, T-36 by grok: judged on the code)
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true, in .zenwave/work/review-S5b at 9e463e0, one run
  (23:00:42-23:08:35, 473 s wall time. Of that, the compose start took about 116 s.)
  - Before the run, docker ps listed nothing.
  - Surefire: 42 tests, 0 failures, 1 error.
    - The error is InventoryBackofficeApiControllerTest.adjustStockTest (T-28, expected).
    - receiveStockTest now passes (T-27).
    - Also green: InventoryServiceTest 15/15, InventoryBackofficeServiceTest 5/5, PaymentsProcessingClientAdapterTest
      5/5, ArchitectureTest 2/2 and ReservationExpiredSchedulerTest 2/2.
  - Failsafe: 35 tests, 1 failure, 0 errors.
    - The failure is InventoryBackofficeApiIntegrationTest.testAdjustStock_201:168 "expected 201 but was 404" (T-28,
      expected).
    - All flow ITs pass: Completed 1/1, Cancelled 4/4, StockGone 1/1, ReservationExpired 1/1, LateAuthorization 1/1.
    - Also green: TransactionalOutbox 2/2 and StreamBindings 1/1.
  - Flaky: none seen (one run, no reruns).
  - One Spring context for the ITs: confirmed.
    - The failsafe log has a single "Started InventoryApiIntegrationTest in 191.069 seconds" line.
    - DockerComposeInitializer started Testcontainers once, at 23:03:21.
    - The ambassador ports were 33169-33171, and the exported SCHEMA_REGISTRY_URL was used.
  - No port clash. When the run ended, another service's stack (project lhukvpr71m8t) was up on 5832/9492/8481/2581,
    the +400 ports of ADR 0005. My own stack's leftover ZooKeeper on 2381 was removed by Ryuk within seconds. I stopped
    nothing.
  - mvn -q spotless:check: no violations reported.
BASELINE: untouched.
  - `git diff --stat c489d26..9e463e0 -- '*.zfl' '*.zdl' '*openapi*.yml' '*asyncapi*.yml' 'src/test/resources/data*'`
    is empty.
  - T-26 and T-27 (S6) touch no baseline file. T-27 changes main code (InventoryBackofficeServiceImpl, EventsMapper,
    InventoryBackofficeApiController). It is not reviewed here; that belongs to the S6 review.

ROUND 1 FINDINGS (reports/review-S5.md)
- SHOULD FIX T-24 timer release faked with saveAll: resolved.
  - PlaceOrderFlowLateAuthorizationIT.java:91, 101-113 now drives the real path:
    1. payments.control(orderId) (NO_PAYMENT);
    2. makeDue (expiresAt moved earlier);
    3. assertTrue(scheduler.expireDueReservations().contains(orderId));
    4. StockReleased RESERVATION_EXPIRED is consumed.
  - The quantity comes back: assertDelta(0,0,0) at :113.
- SHOULD FIX T-24 counters not asserted: resolved. assertDelta(before, now, 0,0,0) runs after the timer release
  (:113), after the NOT_HELD confirm (:129) and after PaymentVoidFailed (:143). before is taken at :98, ahead of the
  reserve, and the reserve delta -1/+1/0 is checked at :102.
- NOTE T-24 no-op release proven only by silence: resolved, :132-141.
  - A second PaymentVoidFailed is sent on the same key, so it lands on the same partition and is consumed in order. It
    carries signalOrderId, a RESERVED order, and that order's StockReleased PAYMENT_VOID_FAILED is awaited. Any event
    for orderId in the meantime fails the test (awaitStockReleased forbiddenOrderId, :205).
  - This proves the first message was consumed, though not that it succeeded. The unchanged lines (:142) and counters
    (:143) cover the effect.
- NOTE T-24 fresh orderId for C-05: unchanged and still fine. C-05 is not touched.
- NOTE T-22/T-34 ReservationExpiredIT cleanup not in finally: resolved.
  - PlaceOrderFlowReservationExpiredIT.java:144-152: finally runs givenNoPayments, then expireDueReservations, then
    payments.reset, in that order.
  - The release asserts moved after finally (:151-152). before moved ahead of the try (:85).
- STANDARDS SHOULD FIX overlay (review-S4 SHOULD FIX 3 rest): resolved.
  - docs/zenwave-sdd-overlay.md:34 drops "no other context's package is needed".
  - :37-42 adds the payments client. Checked against pom.xml:36-38, 371-373 and 408-414.
  - :81-85 covers where timers live and the ArchitectureTest reason. Checked against
    core/application/ReservationExpiredScheduler.java and config/AsyncConfiguration.java:24-25.
  - :86-88 lists the properties. Checked against application.yml:96-108.
  - The review-S4 partial is closed.
- NOTE PaymentsProcessingClientAdapterTest assertThrows(Exception.class): not resolved (no task was assigned).
- NOTE PaymentsProcessingClientConfiguration compact-constructor defaults: not resolved (no task was assigned).
- NOTE LateAuthorizationIT assertTrue(!ours): resolved, assertFalse at :205 and :234. The duplicated Kafka
  consumer/producer helpers are not resolved: there are still five copies (no task was assigned).
- NOTE hard-coded schema registry fallback: resolved for the Testcontainers branch.
  - DockerComposeInitializer.java:51 exports SCHEMA_REGISTRY_URL.
  - The IT fallbacks are now 8281 (ADR 0005).
  - The branch where the stack is already running is still open: see the new SHOULD FIX below.

MODEL AXIS
- OK  T-35 PlaceOrderFlowLateAuthorizationIT  The test now runs the slice path end to end: zfl:147-176, and
  zfl:259-266 for the no-op release. The order is reserve, then ReservationExpired, then
  expireReservation[NoPaymentResult], then StockReleased RESERVATION_EXPIRED. After that, confirm answers NOT_HELD with
  nothing published and lines and counters unchanged. Finally, PaymentVoidFailed leads to a releaseStock no-op. The
  test passed in this run.
- NOTE  T-35 PlaceOrderFlowLateAuthorizationIT.java:144-153  The finally block cleans up only signalOrderId.
  - When it leaks: an assertion fails between reserve(orderId) at :101 and the timer release at :104-105.
  - What leaks: orderId stays RESERVED with expiresAt 09:00 and SKU-003 reserved +1 is committed. After
    payments.reset() it answers STARTED, so no later tick releases it.
  - This is the same class of leak as the S4 NOTE that T-35 fixed in ReservationExpiredIT, and it happens only on
    failure.
  - Fix: in finally, apply the same "if RESERVED, then control, makeDue, tick" step to orderId as well.
- NOTE  T-35 PlaceOrderFlowLateAuthorizationIT.java:136  The signal message carries the key of orderId but the payload
  of signalOrderId. This is a deliberate test device that relies on per-partition ordering, and the javadoc at :54-55
  says so. It is fine as long as the PaymentVoidFailed listener never reads the record key. Today it does not.

STANDARDS AXIS
- SHOULD FIX  T-37 src/test/resources/application-test.yml:8-11  SCHEMA_REGISTRY_URL is not set to
  http://localhost:8281.
  - ADR 0005 ("application-test.yml and the test fallbacks use the test ports") and the board text of T-37 ask for it.
  - When the stack is already running (DockerComposeInitializer.java:79-80), nothing is exported. The app then uses
    the application.yml:47 fallback, http://localhost:8081: the local dev registry, or another service's. The ITs'
    clients fall back to 8281.
  - The app's serializer would register schema ids in one registry while the test consumers resolve them in the other.
    StreamBindingsIntegrationTest:82-85 would fail with 8281 vs 8081.
  - Not hit in this run, which took the Testcontainers branch. Fix: add
    `SCHEMA_REGISTRY_URL: http://localhost:8281` next to DATASOURCE_URL and KAFKA_BOOTSTRAP_SERVERS.
- OK  T-37 against ADR 0005:
  - docker-compose.yml publishes ${POSTGRES_PORT:-5432}, ${ZOOKEEPER_PORT:-2181}, ${KAFKA_PORT:-9092},
    ${KAFKA_PORT_2:-19092} and ${SCHEMA_REGISTRY_PORT:-8081}, so local dev keeps the defaults.
  - The advertised EXTERNAL_PUBLIC listener uses ${KAFKA_PORT:-9092}.
  - The internal ports (kafka:19093, zookeeper:2181) are unchanged.
  - DockerComposeInitializer:41-60 passes 5632/9292/19292/8281/2381 with withEnv.
  - :107-110 probes the service's own host ports before reusing a stack.
  - :49-51 exports all three URLs.
  - application-default.yml and the application.yml fallback (ADR 0004) stay at the defaults.
  - Overlay :104-105 carries the port line.
- NOTE  T-37 StreamBindingsIntegrationTest.java:82-85  The test now compares spring.kafka.properties.schema.registry.url
  with the SCHEMA_REGISTRY_URL it is built from (application.yml:47). That passes for any value, so the test proves
  only the placeholder wiring and no longer checks a literal URL. With random ambassador ports this is acceptable.
  Asserting the URL starts with "http://" and has a port would be marginally stronger.
- NOTE  T-36 docs/zenwave-sdd-overlay.md:107-115  The overlay is stale on two points:
  - It still lists receiveStock as failing ("Still failing: T-27, T-28"). T-27 was merged in this range and
    receiveStockTest and testReceiveStock_201 pass. T-36 followed its board text, which was written before T-27
    finished. Only T-28 (adjustStock) still fails.
  - The duration is "337 s+". This run took 473 s wall time, including about 116 s of compose start.
  - The orchestrator can fold both into the next overlay touch.
- OK  T-35 ReservationExpiredIT and LateAuthorizationIT keep the conventions of the sibling ITs: counters()/assertDelta,
  fresh orderIds, consumer groups per test, and payments.reset() in finally.

PROPOSALS: none
NOT CHECKED:
- DockerComposeInitializer's "stack already running" branch on the test ports: it was not exercised, because this run
  started Testcontainers. To settle it, run `POSTGRES_PORT=5632 KAFKA_PORT=9292 KAFKA_PORT_2=19292
  SCHEMA_REGISTRY_PORT=8281 ZOOKEEPER_PORT=2381 docker-compose up -d` in the checkout, then run the ITs. The
  application-test.yml SHOULD FIX predicts a registry mismatch there.
- Flakiness across runs: only one run was made.
- T-26, T-27 (S6) code: not reviewed. Only the baseline check was done.
