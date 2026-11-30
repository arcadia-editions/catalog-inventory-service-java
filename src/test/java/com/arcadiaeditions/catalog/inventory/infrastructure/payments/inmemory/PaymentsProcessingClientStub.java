package com.arcadiaeditions.catalog.inventory.infrastructure.payments.inmemory;

import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentStatusResult;
import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentsProcessingClient;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * In-memory stub of payments getPaymentStatus: NO_PAYMENT for every order unless a payment was started for it with
 * {@link #givenPaymentStarted(String, String)} (then STARTED). Records the orderIds asked.
 */
public class PaymentsProcessingClientStub implements PaymentsProcessingClient {

    private final Map<String, String> startedPayments = new HashMap<>();
    private final List<String> requestedOrderIds = new ArrayList<>();

    @Override
    public PaymentStatusResult getPaymentStatus(String orderId) {
        requestedOrderIds.add(orderId);
        if (startedPayments.containsKey(orderId)) {
            return new PaymentStatusResult.PaymentStartedResult(orderId, startedPayments.get(orderId));
        }
        return new PaymentStatusResult.NoPaymentResult(orderId);
    }

    /** STARTED for this order, with the PaymentStatus name of payments (e.g. AUTHORIZATION_REQUESTED). */
    public PaymentsProcessingClientStub givenPaymentStarted(String orderId, String status) {
        startedPayments.put(orderId, status);
        return this;
    }

    public List<String> getRequestedOrderIds() {
        return List.copyOf(requestedOrderIds);
    }

    public void reset() {
        startedPayments.clear();
        requestedOrderIds.clear();
    }
}
