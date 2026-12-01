STATUS: complete
TASK: T-15
FILES: src/main/java/com/arcadiaeditions/catalog/inventory/adapters/events/PaymentVoidFailedConsumerService.java, src/main/java/com/arcadiaeditions/catalog/inventory/core/application/mappers/EventsMapper.java, src/test/java/com/arcadiaeditions/catalog/inventory/adapters/events/PaymentVoidFailedConsumerServiceTest.java
RED: PaymentVoidFailedConsumerServiceTest.onPaymentVoidFailedEventV1Test error: UnsupportedOperationException: Not implemented at PaymentVoidFailedConsumerService.onPaymentVoidFailedEventV1 (line 24). Test compiled; behavior missing.
GREEN: mvn test -Dtest=PaymentVoidFailedConsumerServiceTest,InventoryServiceTest -Dsurefire.failIfNoSpecifiedTests=false -> 12 run, 0 failures (consumer 1, InventoryServiceTest 11). mvn -q spotless:check passes.
MODEL: zdl 98-102 done (orderId from the event, reason PAYMENT_VOID_FAILED from the event type, payload reason not copied); zdl 177 done (payment-void-failed-event-v1 calls releaseStock); zfl 255-266 done for PaymentVoidFailed (C-12 CONFIRMED -> RELEASED, one StockReleased). The other three triggers in that block are T-16, untouched.
CHOICES:
- Map on EventsMapper.asReleaseStockInput (constant PAYMENT_VOID_FAILED). orderId via @Named asString because Avro strings are CharSequence. Named so it is not an implicit conversion on the other EventsMapper methods.
- Payload fields other than orderId, and the Kafka headers, are unused.
- Test sets payload reason "void_window_closed" (inline, not a fixture value) so copying the free text cannot pass.
NOT CHECKED: *IT / full suite / Docker (reviewer has the ports). ArchitectureTest. PaymentDeclined, PaymentRetryExhausted, PaymentVoided consumers (T-16). Redelivery (T-14 releaseStock, T-17 flow).
