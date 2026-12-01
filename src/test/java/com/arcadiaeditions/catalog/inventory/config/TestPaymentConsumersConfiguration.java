package com.arcadiaeditions.catalog.inventory.config;

import com.arcadiaeditions.catalog.inventory.adapters.events.PaymentVoidFailedConsumerService;
import com.arcadiaeditions.catalog.inventory.asyncapi.client.IPaymentVoidFailedEventV1ConsumerService;
import com.arcadiaeditions.payments.processing.events.avro.PaymentVoidFailed;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.TransientDataAccessResourceException;

/**
 * PaymentVoidFailed consumer double for Spring tests on the {@code test} profile, loaded by component scan so every
 * IT shares one context (ADR 0006 retry topics and DLQ). Orders not registered by a test go to the real
 * {@link PaymentVoidFailedConsumerService}; registered orders fail every attempt, technically or with an
 * {@link IllegalStateException}.
 */
@Configuration
@Profile(Constants.SPRING_PROFILE_TEST)
public class TestPaymentConsumersConfiguration {

    @Bean
    @Primary
    public FailingPaymentVoidFailedConsumerService failingPaymentVoidFailedConsumerService(
            PaymentVoidFailedConsumerService delegate) {
        return new FailingPaymentVoidFailedConsumerService(delegate);
    }

    public static class FailingPaymentVoidFailedConsumerService implements IPaymentVoidFailedEventV1ConsumerService {

        enum Failure {
            TECHNICAL,
            ILLEGAL_STATE
        }

        private final IPaymentVoidFailedEventV1ConsumerService delegate;
        private final Map<String, Failure> failing = new ConcurrentHashMap<>();
        private final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();

        FailingPaymentVoidFailedConsumerService(IPaymentVoidFailedEventV1ConsumerService delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onPaymentVoidFailedEventV1(PaymentVoidFailed payload, PaymentVoidFailedHeaders headers) {
            String orderId =
                    payload.getOrderId() == null ? null : payload.getOrderId().toString();
            Failure failure = orderId == null ? null : failing.get(orderId);
            if (failure == null) {
                delegate.onPaymentVoidFailedEventV1(payload, headers);
                return;
            }
            attempts.computeIfAbsent(orderId, id -> new AtomicInteger()).incrementAndGet();
            switch (failure) {
                case TECHNICAL ->
                    throw new TransientDataAccessResourceException("simulated: database unavailable for " + orderId);
                case ILLEGAL_STATE -> throw new IllegalStateException("simulated: cannot release " + orderId);
            }
        }

        /** Every attempt for this order fails as if the database were down. */
        public void failTechnically(String orderId) {
            failing.put(orderId, Failure.TECHNICAL);
        }

        /** Every attempt for this order fails with an IllegalStateException. */
        public void failWithIllegalState(String orderId) {
            failing.put(orderId, Failure.ILLEGAL_STATE);
        }

        public int attempts(String orderId) {
            AtomicInteger count = attempts.get(orderId);
            return count == null ? 0 : count.get();
        }
    }
}
