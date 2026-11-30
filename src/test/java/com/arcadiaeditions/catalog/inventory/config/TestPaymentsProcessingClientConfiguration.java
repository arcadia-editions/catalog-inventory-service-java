package com.arcadiaeditions.catalog.inventory.config;

import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentStatusResult;
import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentsProcessingClient;
import com.arcadiaeditions.catalog.inventory.infrastructure.payments.inmemory.PaymentsProcessingClientStub;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;

/**
 * Payments double for Spring tests on the {@code test} profile, loaded by component scan so every IT shares one
 * context. Orders not controlled by a test answer STARTED (the expiry tick does nothing to them); orders a test
 * registers with {@link ControllablePaymentsProcessingClient#control(String)} are answered by the in-memory stub
 * (NO_PAYMENT unless {@code stub().givenPaymentStarted(..)}).
 */
@Configuration
@Profile(Constants.SPRING_PROFILE_TEST)
public class TestPaymentsProcessingClientConfiguration {

    @Bean
    @Primary
    public ControllablePaymentsProcessingClient controllablePaymentsProcessingClient() {
        return new ControllablePaymentsProcessingClient(new PaymentsProcessingClientStub());
    }

    public static class ControllablePaymentsProcessingClient implements PaymentsProcessingClient {

        private final PaymentsProcessingClientStub stub;
        private final Set<String> controlled = ConcurrentHashMap.newKeySet();

        ControllablePaymentsProcessingClient(PaymentsProcessingClientStub stub) {
            this.stub = stub;
        }

        @Override
        public PaymentStatusResult getPaymentStatus(String orderId) {
            if (!controlled.contains(orderId)) {
                return new PaymentStatusResult.PaymentStartedResult(orderId, "AUTHORIZATION_REQUESTED");
            }
            synchronized (stub) {
                return stub.getPaymentStatus(orderId);
            }
        }

        /** Answer this order from the stub (NO_PAYMENT by default). */
        public void control(String orderId) {
            controlled.add(orderId);
        }

        public void givenPaymentStarted(String orderId, String status) {
            control(orderId);
            synchronized (stub) {
                stub.givenPaymentStarted(orderId, status);
            }
        }

        public List<String> requestedOrderIds() {
            synchronized (stub) {
                return stub.getRequestedOrderIds();
            }
        }

        /** Controlled orders now answer NO_PAYMENT: started payments and recorded requests are forgotten. */
        public void givenNoPayments() {
            synchronized (stub) {
                stub.reset();
            }
        }

        /** Back to the default answer (STARTED) for every order. */
        public void reset() {
            controlled.clear();
            synchronized (stub) {
                stub.reset();
            }
        }
    }
}
