package com.arcadiaeditions.catalog.inventory.adapters.events;

import com.arcadiaeditions.catalog.inventory.asyncapi.client.IPaymentVoidFailedEventV1ConsumerService;
import com.arcadiaeditions.catalog.inventory.core.domain.StockReleaseReason;
import com.arcadiaeditions.catalog.inventory.core.inbound.InventoryService;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.ReleaseStockInput;
import com.arcadiaeditions.payments.processing.events.avro.PaymentVoidFailed;
import org.springframework.stereotype.Component;

/**
 * Inbound adapter: payment-void-failed-event-v1 -> InventoryService.releaseStock.
 * The generator does not emit adapters for AsyncAPIGenerator interfaces.
 */
@Component
public class PaymentVoidFailedConsumerService implements IPaymentVoidFailedEventV1ConsumerService {

    private final InventoryService inventoryService;

    public PaymentVoidFailedConsumerService(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @Override
    public void onPaymentVoidFailedEventV1(PaymentVoidFailed payload, PaymentVoidFailedHeaders headers) {
        inventoryService.releaseStock(asReleaseStockInput(payload));
    }

    /**
     * Reason is the event type. The payload's free-text reason is not copied.
     * Avro strings are {@code CharSequence}.
     */
    private static ReleaseStockInput asReleaseStockInput(PaymentVoidFailed payload) {
        CharSequence orderId = payload.getOrderId();
        return new ReleaseStockInput()
                .setOrderId(orderId == null ? null : orderId.toString())
                .setReason(StockReleaseReason.PAYMENT_VOID_FAILED);
    }
}
