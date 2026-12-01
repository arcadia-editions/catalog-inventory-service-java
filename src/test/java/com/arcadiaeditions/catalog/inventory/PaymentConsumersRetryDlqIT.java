package com.arcadiaeditions.catalog.inventory;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.arcadiaeditions.catalog.inventory.config.DockerComposeInitializer;
import com.arcadiaeditions.catalog.inventory.config.TestPaymentConsumersConfiguration.FailingPaymentVoidFailedConsumerService;
import com.arcadiaeditions.payments.processing.events.avro.PaymentVoidFailed;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroDeserializerConfig;
import io.confluent.kafka.serializers.KafkaAvroSerializer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.test.context.ActiveProfiles;

/**
 * ADR 0006: the payments consumers are Spring Kafka listeners with the non-blocking retry topics and the DLQ of the
 * contract's {@code x-error-topics} ({@code ${groupId}.__.${channel.address}.${suffix}}, group catalog_inventory).
 *
 * <p>Real Kafka. The PaymentVoidFailed consumer service is the test double of
 * {@link com.arcadiaeditions.catalog.inventory.config.TestPaymentConsumersConfiguration}, made to fail per orderId.
 * Topics are read as bytes and matched by key (the orderId), so a non-Avro record in a topic does not break a poll.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class PaymentConsumersRetryDlqIT {

    private static final String GROUP = "catalog_inventory";
    private static final String PAYMENT_VOID_FAILED = "payments-processing.payment-void-failed.event.avro.v1";
    private static final List<String> ADDRESSES = List.of(
            "payments-processing.payment-declined.event.avro.v1",
            "payments-processing.payment-retry-exhausted.event.avro.v1",
            "payments-processing.payment-voided.event.avro.v1",
            PAYMENT_VOID_FAILED);
    private static final List<String> SUFFIXES = List.of("retry-5s", "retry-30s", "retry-5m", "dlq");

    @Autowired
    Environment env;

    @Autowired
    KafkaListenerEndpointRegistry registry;

    @Autowired
    FailingPaymentVoidFailedConsumerService paymentVoidFailedConsumer;

    private static String errorTopic(String address, String suffix) {
        return GROUP + ".__." + address + "." + suffix;
    }

    @Test
    void listenersSubscribeToTheContractTopics() {
        Set<String> subscribed = new HashSet<>();
        registry.getListenerContainers().forEach(container -> {
            String[] topics = container.getContainerProperties().getTopics();
            if (topics != null) {
                subscribed.addAll(List.of(topics));
            }
        });
        Set<String> expected = new HashSet<>(ADDRESSES);
        ADDRESSES.forEach(address -> SUFFIXES.forEach(suffix -> expected.add(errorTopic(address, suffix))));
        assertEquals(expected, subscribed);
    }

    @Test
    void technicalFailureGoesThroughTheRetryTopicsToTheDlqWithTheOriginalPayload() {
        String orderId = "ORD-RETRY-" + UUID.randomUUID();
        paymentVoidFailedConsumer.failTechnically(orderId);
        List<String> topics =
                SUFFIXES.stream().map(s -> errorTopic(PAYMENT_VOID_FAILED, s)).toList();

        try (KafkaConsumer<String, byte[]> consumer = newConsumer(topics);
                KafkaProducer<String, Object> producer = newProducer()) {
            PaymentVoidFailed message = new PaymentVoidFailed();
            message.setOrderId(orderId);
            message.setReason("void_window_closed");
            producer.send(new ProducerRecord<>(PAYMENT_VOID_FAILED, orderId, message));
            producer.flush();

            Map<String, ConsumerRecord<String, byte[]>> seen =
                    awaitOnTopics(consumer, orderId, topics, Duration.ofSeconds(90));
            for (String topic : topics) {
                PaymentVoidFailed copy =
                        (PaymentVoidFailed) avro(topic, seen.get(topic).value());
                assertEquals(orderId, copy.getOrderId().toString(), topic);
                assertEquals("void_window_closed", copy.getReason().toString(), topic);
            }
            ConsumerRecord<String, byte[]> dead = seen.get(errorTopic(PAYMENT_VOID_FAILED, "dlq"));
            // retry-topic mode: Spring Kafka's exception headers (kafka_exception-*) and the original topic
            assertTrue(header(dead, KafkaHeaders.EXCEPTION_STACKTRACE)
                    .contains(TransientDataAccessResourceException.class.getName()));
            assertEquals(PAYMENT_VOID_FAILED, header(dead, KafkaHeaders.ORIGINAL_TOPIC));
            assertEquals(4, paymentVoidFailedConsumer.attempts(orderId), "1 attempt + 3 retries");
        }
    }

    @Test
    void illegalStateGoesStraightToTheDlq() {
        String orderId = "ORD-ILLEGAL-" + UUID.randomUUID();
        paymentVoidFailedConsumer.failWithIllegalState(orderId);
        String dlq = errorTopic(PAYMENT_VOID_FAILED, "dlq");
        String retry = errorTopic(PAYMENT_VOID_FAILED, "retry-5s");

        try (KafkaConsumer<String, byte[]> consumer = newConsumer(List.of(dlq, retry));
                KafkaProducer<String, Object> producer = newProducer()) {
            PaymentVoidFailed message = new PaymentVoidFailed();
            message.setOrderId(orderId);
            message.setReason("void_window_closed");
            producer.send(new ProducerRecord<>(PAYMENT_VOID_FAILED, orderId, message));
            producer.flush();

            Map<String, ConsumerRecord<String, byte[]>> seen =
                    awaitOnTopics(consumer, orderId, List.of(dlq), Duration.ofSeconds(60));
            assertEquals(
                    orderId,
                    ((PaymentVoidFailed) avro(dlq, seen.get(dlq).value()))
                            .getOrderId()
                            .toString());
            // a few more polls: nothing reaches the retry topic
            seen.putAll(pollFor(consumer, orderId, Duration.ofSeconds(3)));
            assertNull(seen.get(retry), "IllegalStateException must not be retried");
            assertEquals(1, paymentVoidFailedConsumer.attempts(orderId));
        }
    }

    @Test
    void deserializationErrorGoesStraightToTheDlqWithTheOriginalBytes() {
        String key = "ORD-GARBAGE-" + UUID.randomUUID();
        byte[] garbage = ("not avro " + key).getBytes(StandardCharsets.UTF_8);
        String dlq = errorTopic(PAYMENT_VOID_FAILED, "dlq");
        String retry = errorTopic(PAYMENT_VOID_FAILED, "retry-5s");

        Map<String, Object> props = new HashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, env.getRequiredProperty("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        try (KafkaConsumer<String, byte[]> consumer = newConsumer(List.of(dlq, retry));
                KafkaProducer<String, byte[]> producer = new KafkaProducer<>(props)) {
            producer.send(new ProducerRecord<>(PAYMENT_VOID_FAILED, key, garbage));
            producer.flush();

            Map<String, ConsumerRecord<String, byte[]>> seen =
                    awaitOnTopics(consumer, key, List.of(dlq), Duration.ofSeconds(60));
            assertArrayEquals(garbage, seen.get(dlq).value());
            seen.putAll(pollFor(consumer, key, Duration.ofSeconds(3)));
            assertNull(seen.get(retry), "deserialization errors must not be retried");
        }
    }

    private Map<String, ConsumerRecord<String, byte[]>> awaitOnTopics(
            KafkaConsumer<String, byte[]> consumer, String key, List<String> topics, Duration timeout) {
        Map<String, ConsumerRecord<String, byte[]>> seen = new HashMap<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline && !seen.keySet().containsAll(topics)) {
            collect(consumer, key, seen);
        }
        assertTrue(
                seen.keySet().containsAll(topics),
                "record " + key + " expected on " + topics + ", seen on " + seen.keySet());
        return seen;
    }

    private Map<String, ConsumerRecord<String, byte[]>> pollFor(
            KafkaConsumer<String, byte[]> consumer, String key, Duration window) {
        Map<String, ConsumerRecord<String, byte[]>> seen = new HashMap<>();
        long deadline = System.nanoTime() + window.toNanos();
        while (System.nanoTime() < deadline) {
            collect(consumer, key, seen);
        }
        return seen;
    }

    private static void collect(
            KafkaConsumer<String, byte[]> consumer, String key, Map<String, ConsumerRecord<String, byte[]>> seen) {
        for (ConsumerRecord<String, byte[]> record : consumer.poll(Duration.ofMillis(500))) {
            if (key.equals(record.key())) {
                seen.putIfAbsent(record.topic(), record);
            }
        }
    }

    private static String header(ConsumerRecord<String, byte[]> record, String name) {
        var header = record.headers().lastHeader(name);
        assertNotNull(header, name);
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    private Object avro(String topic, byte[] bytes) {
        try (KafkaAvroDeserializer deserializer = new KafkaAvroDeserializer()) {
            deserializer.configure(
                    Map.of(
                            "schema.registry.url",
                            env.getProperty("SCHEMA_REGISTRY_URL", "http://localhost:8281"),
                            KafkaAvroDeserializerConfig.SPECIFIC_AVRO_READER_CONFIG,
                            true),
                    false);
            return deserializer.deserialize(topic, bytes);
        }
    }

    private KafkaConsumer<String, byte[]> newConsumer(List<String> topics) {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, env.getRequiredProperty("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "t39-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(props);
        consumer.subscribe(topics);
        return consumer;
    }

    private KafkaProducer<String, Object> newProducer() {
        Map<String, Object> props = new HashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, env.getRequiredProperty("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, KafkaAvroSerializer.class);
        props.put("schema.registry.url", env.getProperty("SCHEMA_REGISTRY_URL", "http://localhost:8281"));
        return new KafkaProducer<>(props);
    }
}
