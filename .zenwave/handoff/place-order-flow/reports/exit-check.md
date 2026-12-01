# Exit check: place-order-flow (catalog-inventory side)

skill: zenwave-tasks-from-code-and-models, check mode (read-only)
date: 2026-12-01
checked: .zenwave/work/integration, branch afk/place-order-flow @ aff42d2 (board: 41 tasks done, S0..S7 review PASS)
models: ZFL arcadia-editions-architecture/business-flows/place-order-flow.zfl; ZDL catalog-inventory-api/domain-model.zdl;
payments ZDL payments-processing-api/domain-model.zdl. Paths below: ZFL = place-order-flow.zfl, ZDL = catalog-inventory-api/domain-model.zdl,
code = src/main/java/com/arcadiaeditions/catalog/inventory/, tests = src/test/java/com/arcadiaeditions/catalog/inventory/.
Not re-raised: P-02 (open), ADR 0002, 0005, 0006.

## Step 2: models hold

- lint `--strict` ZDL: OK, exit 0, no `zdl.data-lineage` warnings.
- staleness: service-all 0.2.1 jar (`zenwave-scripts.zw` and `pom.xml` agree) vs working copy of `domain-model.zdl`, `openapi.yml`,
  `asyncapi.yml`, `asyncapi-client.yml`: no difference.
- identities ZFL <-> ZDL: every `@zdl(...)` resolves; catalog commands reserveStock, confirmStockReservation, releaseStock,
  expireReservation (ZDL:171,194,179,189), events StockReleased (ZDL:198), StockReservationConfirmed (ZDL:211), responses
  StockReservedResult, StockUnavailableResult, StockReservationConfirmedResult, StockReservationNotHeldResult (ZDL:146,157,121,127)
  exist; getPaymentStatus / NoPaymentResult / PaymentStartedResult (payments ZDL:198,126,130); consumed PaymentDeclined,
  PaymentRetryExhausted, PaymentVoided, PaymentVoidFailed (payments ZDL:212,239,267,277); other contexts' commands named in the
  flow all exist. `@compensates(reserveStock|authorizePayment|startOrderCheckout|scheduleFulfillment)` name commands. No model gap.

## Step 3: paths (catalog steps only; other contexts are their own boards)

| Slice | Path | Catalog steps |
|---|---|---|
| S1 completed | StartOrderCheckout > startOrderCheckout > reserveStock[StockReservedResult] > OrderCreated > authorizePayment[authorized] > confirmOrder > confirmStockReservation[confirmed] > StockReservationConfirmed > ... > completed | reserveStock, confirmStockReservation |
| S2 stockGone | ... reserveStock[StockUnavailableResult] > StockUnavailable > sendStockUnavailableNotification > stockGone | reserveStock unavailable |
| S3 orderCancelled (payment) | PaymentDeclined / PaymentRetryExhausted / PaymentVoided (FulfillmentFailed, PaymentCaptureFailed, OrderConfirmationRejected) / PaymentVoidFailed > releaseStock > StockReleased > cancelOrder > orderCancelled | releaseStock + 4 listeners |
| S4 orderCancelled (timer) | ReservationExpired > expireReservation > getPaymentStatus[NoPaymentResult] > StockReleased > cancelOrder > orderCancelled; [PaymentStartedResult]: nothing | timer, expireReservation, getPaymentStatus client |
| S5 late authorization | PaymentAuthorized (after expiry) > confirmOrder > confirmStockReservation[NotHeld] > OrderConfirmationRejected > voidPayment > PaymentVoided/VoidFailed > releaseStock (no-op) > orderCancelled | confirm NOT_HELD, release no-op |
| (none) notificationFailed | NotificationDeliveryFailed | no catalog step |
| (none) payment retry loop | PaymentFailed > retryPayment > PaymentRetried > reauthorizePayment | payments only; its exit PaymentRetryExhausted is S3 |

## Step 4: coverage, element by element

### Commands

| Model | Code | Tests | Status |
|---|---|---|---|
| reserveStock reserved: per-line RESERVED reservation, UUIDv7 id, reservedAt / expiresAt = +10 min from Clock, counters (ADR 0002), sum per sku, RESERVED result (ZFL:101-105, ZDL:56-67,84-90,140-155,169-171) | core/application/InventoryServiceImpl.java:61-128 | core/application/InventoryServiceTest.java:37; adapters/web/InventoryApiControllerTest.java:31; adapters/web/InventoryApiIntegrationTest.java:18; PlaceOrderFlowCompletedIT.java:56 | covered |
| reserveStock unavailable: no reservation, no counter change, every short line, unknown sku = 0 (ZFL:104, ZDL:157-164) | InventoryServiceImpl.java:69-93 | InventoryServiceTest.java:89; InventoryApiIntegrationTest.java:57; PlaceOrderFlowStockGoneIT.java:64 | covered |
| reserveStock orderId already reserved throws (T-07) | InventoryServiceImpl.java:65-67 | InventoryServiceTest.java:125 | covered |
| confirmStockReservation confirmed: RESERVED -> CONFIRMED + confirmedAt, counters, one StockReservationConfirmed with items (ZFL:171-176, ZDL:93-95,115-124,191-194,211-219) | InventoryServiceImpl.java:211-251 | InventoryServiceTest.java:317; InventoryApiControllerTest.java:45; InventoryApiIntegrationTest.java:135; PlaceOrderFlowCompletedIT.java:56 | covered |
| confirmStockReservation redelivery (all CONFIRMED: CONFIRMED, no change, no event) (ZDL:191) | InventoryServiceImpl.java:220-223 | InventoryServiceTest.java:365 | covered |
| confirmStockReservation NOT_HELD (some line not RESERVED; unknown order per ADR 0002) (ZFL:167-168,175, ZDL:126-129) | InventoryServiceImpl.java:216-227 | InventoryServiceTest.java:385, :398, :417; PlaceOrderFlowLateAuthorizationIT.java:86 | covered |
| releaseStock: RESERVED / CONFIRMED -> RELEASED + releasedAt + reason, counters per source state, one StockReleased per order (ZFL:262-266, ZDL:97-102,173-179,198-207) | InventoryServiceImpl.java:130-168 | InventoryServiceTest.java:141, :187; TransactionalOutboxIntegrationTest.java:61, :84; PlaceOrderFlowCancelledIT.java:74,123,139,154 | covered |
| releaseStock no-op, no event, when already RELEASED / no reservations (ZFL:67-68,259-260, ZDL:173) | InventoryServiceImpl.java:134-139 | InventoryServiceTest.java:211, :229; PlaceOrderFlowLateAuthorizationIT.java:86; PlaceOrderFlowCancelledIT.java:74 (redelivery) | covered |
| expireReservation: RESERVED lines only; none = no-op, no payments call; getPaymentStatus; NO_PAYMENT -> RELEASED RESERVATION_EXPIRED, counters, one StockReleased; STARTED -> nothing (ZFL:280-297, ZDL:104-107,181-189) | InventoryServiceImpl.java:170-209 | InventoryServiceTest.java:240, :270, :292; PlaceOrderFlowReservationExpiredIT.java:77 | covered |
| @transition guards (ZDL:170,178,188,193) | core/domain/StockReservationTransitions.java:9-19 (called InventoryServiceImpl.java:140,186,228) | via the command tests above (guards reached only after the no-op branches) | covered |

### Events (produced)

| Model | Code | Tests | Status |
|---|---|---|---|
| StockReleased, topic catalog-inventory.stock-released.event.avro.v1 (ZDL:197-207) | EventsMapper.java:27-32; InventoryServiceImpl.java:164-166, :204-207; application.yml:71; outbox (ADR 0003) | InventoryServiceTest.java:141 (payload fields), :240; TransactionalOutboxIntegrationTest.java:61; StreamBindingsIntegrationTest.java:45; PlaceOrderFlowCancelledIT, PlaceOrderFlowReservationExpiredIT | covered |
| StockReservationConfirmed, topic catalog-inventory.stock-reservation-confirmed.event.avro.v1 (ZDL:210-219) | EventsMapper.java:21-23; InventoryServiceImpl.java:247-249; application.yml:74 | InventoryServiceTest.java:317 (payload fields); StreamBindingsIntegrationTest.java:45; PlaceOrderFlowCompletedIT.java:56 | covered |

### Listeners (consumed, `@asyncapi` ZDL:174-177, ZFL:263) and reason from the event type (ZDL:100-101)

| Model | Code | Tests | Status |
|---|---|---|---|
| payment-declined-event-v1 -> releaseStock PAYMENT_DECLINED | adapters/events/PaymentsEventsKafkaListener.java:54-59; PaymentDeclinedConsumerService.java:23-37 | PaymentDeclinedConsumerServiceTest.java:30; PlaceOrderFlowCancelledIT.java:123 | covered |
| payment-retry-exhausted-event-v1 -> PAYMENT_RETRY_EXHAUSTED | PaymentsEventsKafkaListener.java:61-69; PaymentRetryExhaustedConsumerService.java:23-37 | PaymentRetryExhaustedConsumerServiceTest.java:31; PlaceOrderFlowCancelledIT.java:139 | covered |
| payment-voided-event-v1 -> PAYMENT_VOIDED | PaymentsEventsKafkaListener.java:71-76; PaymentVoidedConsumerService.java:23-37 | PaymentVoidedConsumerServiceTest.java:30; PlaceOrderFlowCancelledIT.java:154 | covered |
| payment-void-failed-event-v1 -> PAYMENT_VOID_FAILED | PaymentsEventsKafkaListener.java:78-83; PaymentVoidFailedConsumerService.java:23-37 | PaymentVoidFailedConsumerServiceTest.java:30; PlaceOrderFlowCancelledIT.java:74; PlaceOrderFlowLateAuthorizationIT.java:86 | covered |
| x-error-topics retry-5s/30s/5m + dlq (asyncapi-client.yml:33-43 etc., ADR 0006) | config/KafkaConsumersConfiguration.java:45-132 | PaymentConsumersRetryDlqIT.java:78, :92, :124, :153 | covered |

### Timer and outbound call

| Model | Code | Tests | Status |
|---|---|---|---|
| ReservationExpired `@time("10 minutes after OrderCreated")`, `@timer(channel: reservation-expired-event-v1)` (ZFL:274-278, ZDL:186) | core/application/ReservationExpiredScheduler.java:45-71; StockReservationRepository.java:22 | ReservationExpiredSchedulerTest.java:44, :72; StockReservationRepositoryIntegrationTest.java:75; PlaceOrderFlowReservationExpiredIT.java:77 | covered |
| `@calls getPaymentStatus` NoPaymentResult / PaymentStartedResult (ZFL:288,293-297, ZDL:187, payments ZDL:196-198) | core/outbound/payments/PaymentsProcessingClient.java:14; PaymentStatusResult.java:9,12; infrastructure/payments/PaymentsProcessingClientAdapter.java:25-36 | PaymentsProcessingClientAdapterTest.java:41, :56, :70, :77, :96; PaymentsProcessingClientStubTest.java:30, :39 | covered |

### Rules

| Rule | Code | Tests | Status |
|---|---|---|---|
| correlation by orderId / sku (ZDL:59, 225) | StockReservationRepository.java:17; InventoryPositionRepository.java:17 | StockReservationRepositoryIntegrationTest.java:35; InventoryPositionRepositoryIntegrationTest.java:34 | covered |
| redelivery no-op, no event (ZFL:67-68) | see confirm / release / expire rows | see those rows | covered |
| reason from event type, never free text (ZDL:100-101) | 4 consumer services | 4 consumer tests | covered |
| counter rule (ADR 0002) | InventoryServiceImpl.java:107-111, :146-159, :191-200, :238-243 | InventoryServiceTest counters asserted in every command test; flow ITs assert deltas | covered |
| transactional outbox (ADR 0003) | config/EventExternalizationConfiguration.java | TransactionalOutboxIntegrationTest.java:61, :84 | covered |
| ReserveStockInput `items minlength(1)`, item `quantity min(1)` (ZDL:86, 88; openapi.yml:174, 339) | generated DTO validation: ReserveStockInputDTO `@Size(min = 1)`, ReserveStockItemInputDTO `@Min(1)`, controller `@Valid` | **none**: InventoryApiIntegrationTest.java:108 (testReserveStock_400) only sends `orderId: null` | test missing |
| required orderId / reason (ZDL:85,94,99,101,106) | generated `@NotNull` DTO validation; consumer services set reason | InventoryApiIntegrationTest.java:108, :168 | covered |

### Project checks (evidence)

- `mvn -DskipTests compile`: BUILD SUCCESS (114 sources).
- `TODO` markers in src/main: none. src/test: only `InMemoryJpaRepository` unsupported generic methods (not used by the flow).
- focused unit tests (no Docker): InventoryServiceTest (15), InventoryApiControllerTest (2), the 4 consumer service tests, ReservationExpiredSchedulerTest (2),
  PaymentsProcessingClientStubTest (4), PaymentsProcessingClientAdapterTest (5), ArchitectureTest (2): 35 run, 0 failures. Full suite not run (passed in review-S7).
- MapStruct unmapped targets: all in mappers the flow does not call at runtime (not a runtime break):
  - `core/application/mappers/InventoryServiceMapper.java` (lines 17-40): never called; `InventoryServiceImpl.java:31` keeps an unused
    `inventoryServiceMapper` field (T-40 removed the same field from the backoffice service).
  - `core/application/mappers/EventsMapper.java:25` single-arg `asStockReleased(StockReservation)` ("reason, items" unmapped): the
    generated one-event-per-reservation form, unused since T-14 (the order-level overload at :27-32 is used).
  - `core/application/mappers/InventoryBackofficeServiceMapper.java`: backoffice, outside the flow.
  These are standards NOTEs (dead generated-once code), not model gaps; listed as an optional cleanup below, not in MISSING.

## MISSING

1. **T-42 mechanical AFK reserveStock rejects an empty items list and a line quantity below 1 with 400**
   - model: ZDL:84-90 (`items ... required minlength(1)`, `quantity Integer required min(1)`), catalog-inventory-api/openapi.yml:174, :339
   - code: none expected (generated DTO bean validation already enforces it); test only
   - test data: none (request bodies only; no row touched)
   - tests: InventoryApiIntegrationTest#testReserveStockEmptyItems_400, InventoryApiIntegrationTest#testReserveStockQuantityZero_400 (assert 400, no StockReservation row for the orderId, SKU counters unchanged)
   - should have been covered by: T-09 / T-01 (T-01 fixed only the generated `_400` for a null orderId)

Optional cleanup (not a model gap, standards NOTE): remove the unused `inventoryServiceMapper` field of InventoryServiceImpl.java:31 and the unused single-arg
`EventsMapper.asStockReleased(StockReservation)` (EventsMapper.java:25), as T-40 did for the backoffice service; tests: InventoryServiceTest, ArchitectureTest.

No other gap: every catalog command, outcome, produced event, listener, timer, outbound call and rule of place-order-flow has code and a focused or flow test.
