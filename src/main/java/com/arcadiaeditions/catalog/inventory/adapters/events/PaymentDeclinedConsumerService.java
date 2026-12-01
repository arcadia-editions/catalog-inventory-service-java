package com.arcadiaeditions.catalog.inventory.adapters.events;

import com.arcadiaeditions.catalog.inventory.asyncapi.client.IPaymentDeclinedEventV1ConsumerService;
import com.arcadiaeditions.catalog.inventory.core.domain.StockReleaseReason;
import com.arcadiaeditions.catalog.inventory.core.inbound.InventoryService;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.ReleaseStockInput;
import com.arcadiaeditions.payments.processing.events.avro.PaymentDeclined;
import org.springframework.stereotype.Component;

/**
 * Inbound adapter: payment-declined-event-v1 -> InventoryService.releaseStock.
 * The generator does not emit adapters for AsyncAPIGenerator interfaces.
 */
@Component
public class PaymentDeclinedConsumerService implements IPaymentDeclinedEventV1ConsumerService {

    private final InventoryService inventoryService;

    public PaymentDeclinedConsumerService(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @Override
    public void onPaymentDeclinedEventV1(PaymentDeclined payload, PaymentDeclinedHeaders headers) {
        inventoryService.releaseStock(asReleaseStockInput(payload));
    }

    /**
     * Reason is the event type. The payload's free-text reason is not copied.
     * Avro strings are {@code CharSequence}.
     */
    private static ReleaseStockInput asReleaseStockInput(PaymentDeclined payload) {
        CharSequence orderId = payload.getOrderId();
        return new ReleaseStockInput()
                .setOrderId(orderId == null ? null : orderId.toString())
                .setReason(StockReleaseReason.PAYMENT_DECLINED);
    }
}
