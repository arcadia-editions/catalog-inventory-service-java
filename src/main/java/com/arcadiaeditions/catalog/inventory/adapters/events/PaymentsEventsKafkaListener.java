package com.arcadiaeditions.catalog.inventory.adapters.events;

import com.arcadiaeditions.catalog.inventory.asyncapi.client.IPaymentDeclinedEventV1ConsumerService;
import com.arcadiaeditions.catalog.inventory.asyncapi.client.IPaymentRetryExhaustedEventV1ConsumerService;
import com.arcadiaeditions.catalog.inventory.asyncapi.client.IPaymentVoidFailedEventV1ConsumerService;
import com.arcadiaeditions.catalog.inventory.asyncapi.client.IPaymentVoidedEventV1ConsumerService;
import com.arcadiaeditions.payments.processing.events.avro.PaymentDeclined;
import com.arcadiaeditions.payments.processing.events.avro.PaymentRetryExhausted;
import com.arcadiaeditions.payments.processing.events.avro.PaymentVoidFailed;
import com.arcadiaeditions.payments.processing.events.avro.PaymentVoided;
import java.util.List;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Component;

/**
 * Spring Kafka listeners of the payments events (ADR 0006), in place of the generated Spring Cloud Stream function
 * consumers. Each one builds the generated headers object, as the generated consumer did, and calls the same
 * consumer service. Retry topics and DLQ: {@code config.KafkaConsumersConfiguration}. An exception thrown here goes to
 * the next retry topic, or straight to the DLQ when it cannot succeed on retry.
 */
@Component
public class PaymentsEventsKafkaListener {

    /** asyncapi-client.yml channel addresses. */
    public static final String PAYMENT_DECLINED_TOPIC = "payments-processing.payment-declined.event.avro.v1";

    public static final String PAYMENT_RETRY_EXHAUSTED_TOPIC =
            "payments-processing.payment-retry-exhausted.event.avro.v1";
    public static final String PAYMENT_VOIDED_TOPIC = "payments-processing.payment-voided.event.avro.v1";
    public static final String PAYMENT_VOID_FAILED_TOPIC = "payments-processing.payment-void-failed.event.avro.v1";

    public static final List<String> TOPICS = List.of(
            PAYMENT_DECLINED_TOPIC, PAYMENT_RETRY_EXHAUSTED_TOPIC, PAYMENT_VOIDED_TOPIC, PAYMENT_VOID_FAILED_TOPIC);

    private static final String GROUP_ID = "${spring.kafka.consumer.group-id}";

    private final IPaymentDeclinedEventV1ConsumerService paymentDeclined;
    private final IPaymentRetryExhaustedEventV1ConsumerService paymentRetryExhausted;
    private final IPaymentVoidedEventV1ConsumerService paymentVoided;
    private final IPaymentVoidFailedEventV1ConsumerService paymentVoidFailed;

    public PaymentsEventsKafkaListener(
            IPaymentDeclinedEventV1ConsumerService paymentDeclined,
            IPaymentRetryExhaustedEventV1ConsumerService paymentRetryExhausted,
            IPaymentVoidedEventV1ConsumerService paymentVoided,
            IPaymentVoidFailedEventV1ConsumerService paymentVoidFailed) {
        this.paymentDeclined = paymentDeclined;
        this.paymentRetryExhausted = paymentRetryExhausted;
        this.paymentVoided = paymentVoided;
        this.paymentVoidFailed = paymentVoidFailed;
    }

    @KafkaListener(id = "payment-declined-event-v1-listener", topics = PAYMENT_DECLINED_TOPIC, groupId = GROUP_ID)
    public void onPaymentDeclinedEventV1(Message<PaymentDeclined> message) {
        var headers = new IPaymentDeclinedEventV1ConsumerService.PaymentDeclinedHeaders();
        headers.putAll(message.getHeaders());
        paymentDeclined.onPaymentDeclinedEventV1(message.getPayload(), headers);
    }

    @KafkaListener(
            id = "payment-retry-exhausted-event-v1-listener",
            topics = PAYMENT_RETRY_EXHAUSTED_TOPIC,
            groupId = GROUP_ID)
    public void onPaymentRetryExhaustedEventV1(Message<PaymentRetryExhausted> message) {
        var headers = new IPaymentRetryExhaustedEventV1ConsumerService.PaymentRetryExhaustedHeaders();
        headers.putAll(message.getHeaders());
        paymentRetryExhausted.onPaymentRetryExhaustedEventV1(message.getPayload(), headers);
    }

    @KafkaListener(id = "payment-voided-event-v1-listener", topics = PAYMENT_VOIDED_TOPIC, groupId = GROUP_ID)
    public void onPaymentVoidedEventV1(Message<PaymentVoided> message) {
        var headers = new IPaymentVoidedEventV1ConsumerService.PaymentVoidedHeaders();
        headers.putAll(message.getHeaders());
        paymentVoided.onPaymentVoidedEventV1(message.getPayload(), headers);
    }

    @KafkaListener(id = "payment-void-failed-event-v1-listener", topics = PAYMENT_VOID_FAILED_TOPIC, groupId = GROUP_ID)
    public void onPaymentVoidFailedEventV1(Message<PaymentVoidFailed> message) {
        var headers = new IPaymentVoidFailedEventV1ConsumerService.PaymentVoidFailedHeaders();
        headers.putAll(message.getHeaders());
        paymentVoidFailed.onPaymentVoidFailedEventV1(message.getPayload(), headers);
    }
}
