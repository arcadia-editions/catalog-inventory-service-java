package com.arcadiaeditions.catalog.inventory.adapters.events;

import com.arcadiaeditions.catalog.inventory.asyncapi.client.IPaymentRetryExhaustedEventV1ConsumerService;
import com.arcadiaeditions.catalog.inventory.core.domain.StockReleaseReason;
import com.arcadiaeditions.catalog.inventory.core.inbound.InventoryService;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.ReleaseStockInput;
import com.arcadiaeditions.payments.processing.events.avro.PaymentRetryExhausted;
import org.springframework.stereotype.Component;

/**
 * Inbound adapter: payment-retry-exhausted-event-v1 -> InventoryService.releaseStock.
 * The generator does not emit adapters for AsyncAPIGenerator interfaces.
 */
@Component
public class PaymentRetryExhaustedConsumerService implements IPaymentRetryExhaustedEventV1ConsumerService {

    private final InventoryService inventoryService;

    public PaymentRetryExhaustedConsumerService(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @Override
    public void onPaymentRetryExhaustedEventV1(PaymentRetryExhausted payload, PaymentRetryExhaustedHeaders headers) {
        inventoryService.releaseStock(asReleaseStockInput(payload));
    }

    /**
     * Reason is the event type. The payload's free-text reason is not copied.
     * Avro strings are {@code CharSequence}.
     */
    private static ReleaseStockInput asReleaseStockInput(PaymentRetryExhausted payload) {
        CharSequence orderId = payload.getOrderId();
        return new ReleaseStockInput()
                .setOrderId(orderId == null ? null : orderId.toString())
                .setReason(StockReleaseReason.PAYMENT_RETRY_EXHAUSTED);
    }
}
