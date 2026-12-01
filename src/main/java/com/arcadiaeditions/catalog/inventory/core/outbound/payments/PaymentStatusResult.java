package com.arcadiaeditions.catalog.inventory.core.outbound.payments;

/** The responses of getPaymentStatus the flow names (place-order-flow.zfl: NoPaymentResult, PaymentStartedResult). */
public sealed interface PaymentStatusResult {

    String orderId();

    /** NO_PAYMENT: payments never started for the order. */
    record NoPaymentResult(String orderId) implements PaymentStatusResult {}

    /** STARTED: a Payment exists for the order, in any status (the PaymentStatus name of payments). */
    record PaymentStartedResult(String orderId, String status) implements PaymentStatusResult {}
}
