package com.arcadiaeditions.catalog.inventory.adapters.events;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.arcadiaeditions.catalog.inventory.asyncapi.client.IPaymentRetryExhaustedEventV1ConsumerService;
import com.arcadiaeditions.catalog.inventory.config.ServicesInMemoryConfig;
import com.arcadiaeditions.catalog.inventory.config.TestClock;
import com.arcadiaeditions.catalog.inventory.core.domain.ReservationStatus;
import com.arcadiaeditions.catalog.inventory.core.domain.StockReleaseReason;
import com.arcadiaeditions.payments.processing.events.avro.PaymentRetryExhausted;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * PaymentRetryExhausted releases the reserved lines of the order (C-02).
 * The release reason is the event type, never the payload's free-text reason.
 */
class PaymentRetryExhaustedConsumerServiceTest {

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();

    PaymentRetryExhaustedConsumerService consumer =
            new PaymentRetryExhaustedConsumerService(context.inventoryService());

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    @Test
    void onPaymentRetryExhaustedEventV1Test() {
        // C-02: ORD-002, SKU-002x2 + SKU-003x1, RESERVED (data.sql header)
        var payload = new PaymentRetryExhausted();
        payload.setOrderId("ORD-002");
        payload.setReason("issuer_unavailable");

        consumer.onPaymentRetryExhaustedEventV1(
                payload, new IPaymentRetryExhaustedEventV1ConsumerService.PaymentRetryExhaustedHeaders());

        var saved = context.stockReservationRepository().findByOrderId("ORD-002");
        assertEquals(2, saved.size());
        saved.forEach(r -> {
            assertEquals(ReservationStatus.RELEASED, r.getStatus());
            assertEquals(StockReleaseReason.PAYMENT_RETRY_EXHAUSTED, r.getReleaseReason());
            assertEquals(TestClock.NOW, r.getReleasedAt());
        });

        var events = context.getEventsProducerInMemoryContext()
                .inventoryEventsProducer()
                .getOnStockReleasedCapturedMessages();
        assertEquals(1, events.size());
        var event = (com.arcadiaeditions.catalog.inventory.events.avro.StockReleased)
                events.get(0).getPayload();
        assertEquals("ORD-002", event.getOrderId().toString());
        assertEquals(
                com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.PAYMENT_RETRY_EXHAUSTED,
                event.getReason());
    }
}
