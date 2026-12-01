package com.arcadiaeditions.catalog.inventory.core.outbound.payments;

/**
 * Outbound port to Payments Processing (ZDL {@code @calls(zdl: PaymentsProcessingZdl, command:
 * PaymentsProcessingService.getPaymentStatus)}, ZFL {@code call getPaymentStatus}).
 */
public interface PaymentsProcessingClient {

    /**
     * POST /payments/status: {@link PaymentStatusResult.NoPaymentResult} when payments has no Payment for the order,
     * {@link PaymentStatusResult.PaymentStartedResult} for any existing Payment. Any other answer is a technical
     * failure (exception).
     */
    PaymentStatusResult getPaymentStatus(String orderId);
}
