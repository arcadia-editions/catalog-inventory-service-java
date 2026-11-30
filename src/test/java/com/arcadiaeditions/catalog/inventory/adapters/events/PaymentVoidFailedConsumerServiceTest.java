package com.arcadiaeditions.catalog.inventory.adapters.events;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.arcadiaeditions.catalog.inventory.asyncapi.client.IPaymentVoidFailedEventV1ConsumerService;
import com.arcadiaeditions.catalog.inventory.config.ServicesInMemoryConfig;
import com.arcadiaeditions.catalog.inventory.config.TestClock;
import com.arcadiaeditions.catalog.inventory.core.domain.ReservationStatus;
import com.arcadiaeditions.catalog.inventory.core.domain.StockReleaseReason;
import com.arcadiaeditions.payments.processing.events.avro.PaymentVoidFailed;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * PaymentVoidFailed releases the confirmed reservations of the order (C-12).
 * The release reason is the event type, never the payload's free-text reason.
 */
class PaymentVoidFailedConsumerServiceTest {

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();

    PaymentVoidFailedConsumerService consumer = new PaymentVoidFailedConsumerService(context.inventoryService());

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    @Test
    void onPaymentVoidFailedEventV1Test() {
        // C-12: ORD-012, SKU-003x1, CONFIRMED (data.sql header)
        var payload = new PaymentVoidFailed();
        payload.setOrderId("ORD-012");
        payload.setReason("void_window_closed");

        consumer.onPaymentVoidFailedEventV1(
                payload, new IPaymentVoidFailedEventV1ConsumerService.PaymentVoidFailedHeaders());

        var saved = context.stockReservationRepository().findByOrderId("ORD-012");
        assertEquals(1, saved.size());
        saved.forEach(r -> {
            assertEquals(ReservationStatus.RELEASED, r.getStatus());
            assertEquals(StockReleaseReason.PAYMENT_VOID_FAILED, r.getReleaseReason());
            assertEquals(TestClock.NOW, r.getReleasedAt());
        });

        var events = context.getEventsProducerInMemoryContext()
                .inventoryEventsProducer()
                .getOnStockReleasedCapturedMessages();
        assertEquals(1, events.size());
        var event = (com.arcadiaeditions.catalog.inventory.events.avro.StockReleased)
                events.get(0).getPayload();
        assertEquals("ORD-012", event.getOrderId().toString());
        assertEquals(
                com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.PAYMENT_VOID_FAILED,
                event.getReason());
    }
}
