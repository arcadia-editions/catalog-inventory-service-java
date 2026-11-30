package com.arcadiaeditions.catalog.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.http.HttpMethod.POST;

import com.arcadiaeditions.catalog.inventory.config.DockerComposeInitializer;
import com.arcadiaeditions.catalog.inventory.core.domain.ReservationStatus;
import com.arcadiaeditions.catalog.inventory.core.domain.StockReleaseReason;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.StockReservationRepository;
import com.arcadiaeditions.payments.processing.events.avro.PaymentVoidFailed;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroDeserializerConfig;
import io.confluent.kafka.serializers.KafkaAvroSerializer;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.servlet.client.MockMvcWebTestClient;
import org.springframework.web.context.WebApplicationContext;

/**
 * place-order-flow, catalog side, late authorization (C-05/C-06 shape): the timer released the stock, then the
 * authorization arrives. confirmStockReservation answers NOT_HELD and publishes nothing; the release that follows
 * (PaymentVoidFailed) is a no-op: no StockReleased, lines unchanged.
 *
 * <p>Not transactional, real Kafka. A fresh orderId carries the C-05 shape (approved fixtures untouched); counters
 * are not asserted.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class PlaceOrderFlowLateAuthorizationIT {

    private static final String STOCK_RELEASED_TOPIC = "catalog-inventory.stock-released.event.avro.v1";
    private static final String STOCK_CONFIRMED_TOPIC = "catalog-inventory.stock-reservation-confirmed.event.avro.v1";
    private static final String PAYMENT_VOID_FAILED_TOPIC = "payments-processing.payment-void-failed.event.avro.v1";

    @Autowired
    WebApplicationContext context;

    @Autowired
    StockReservationRepository reservations;

    @Autowired
    Environment env;

    @Test
    void lateAuthorizationIsNotHeldAndReleaseIsNoOp() {
        WebTestClient client =
                MockMvcWebTestClient.bindToApplicationContext(context).build();
        String orderId = "ORD-LATE-" + UUID.randomUUID();

        try (KafkaConsumer<String, Object> consumer = newConsumer();
                KafkaProducer<String, Object> producer = newProducer()) {
            consumer.subscribe(List.of(STOCK_RELEASED_TOPIC, STOCK_CONFIRMED_TOPIC));
            consumer.poll(Duration.ofSeconds(2));

            // C-05 shape: SKU-003 x1, RESERVED, then released by the timer
            client.method(POST)
                    .uri("/api/inventory/reservations/reserve")
                    .accept(MediaType.APPLICATION_JSON)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("""
                        {"orderId":"%s","items":[{"sku":"SKU-003","quantity":1}]}
                        """.formatted(orderId))
                    .exchange()
                    .expectStatus()
                    .isEqualTo(201)
                    .expectBody()
                    .jsonPath("$.outcome")
                    .isEqualTo("RESERVED");
            Instant releasedAt = Instant.now();
            var lines = reservations.findByOrderId(orderId);
            assertEquals(1, lines.size());
            lines.forEach(r -> r.setStatus(ReservationStatus.RELEASED)
                    .setReleaseReason(StockReleaseReason.RESERVATION_EXPIRED)
                    .setReleasedAt(releasedAt));
            reservations.saveAll(lines);

            // late authorization: confirm answers NOT_HELD
            client.method(POST)
                    .uri("/api/inventory/reservations/confirm")
                    .accept(MediaType.APPLICATION_JSON)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"orderId\":\"%s\"}".formatted(orderId))
                    .exchange()
                    .expectStatus()
                    .isEqualTo(201)
                    .expectBody()
                    .jsonPath("$.outcome")
                    .isEqualTo("NOT_HELD");
            assertNothingPublished(consumer, orderId, Duration.ofSeconds(10));
            assertLinesUnchanged(orderId, releasedAt);

            // the void of the late authorization fails: releaseStock is a no-op
            PaymentVoidFailed message = new PaymentVoidFailed();
            message.setOrderId(orderId);
            message.setReason("void_window_closed");
            producer.send(new ProducerRecord<>(PAYMENT_VOID_FAILED_TOPIC, orderId, message));
            producer.flush();
            assertNothingPublished(consumer, orderId, Duration.ofSeconds(15));
            assertLinesUnchanged(orderId, releasedAt);
        }
    }

    private void assertLinesUnchanged(String orderId, Instant releasedAt) {
        var saved = reservations.findByOrderId(orderId);
        assertEquals(1, saved.size());
        saved.forEach(r -> {
            assertEquals(ReservationStatus.RELEASED, r.getStatus());
            assertEquals(StockReleaseReason.RESERVATION_EXPIRED, r.getReleaseReason());
            assertNotNull(r.getReleasedAt());
            assertEquals(releasedAt.toEpochMilli(), r.getReleasedAt().toEpochMilli());
            assertNull(r.getConfirmedAt());
        });
    }

    private static void assertNothingPublished(
            KafkaConsumer<String, Object> consumer, String orderId, Duration window) {
        long deadline = System.nanoTime() + window.toNanos();
        while (System.nanoTime() < deadline) {
            for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(500))) {
                boolean ours = record.value() instanceof GenericRecord event
                        && orderId.equals(String.valueOf(event.get("orderId")));
                assertTrue(!ours, "unexpected event on " + record.topic() + " for " + orderId);
            }
        }
    }

    private KafkaConsumer<String, Object> newConsumer() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, env.getRequiredProperty("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "t24-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, KafkaAvroDeserializer.class);
        props.put("schema.registry.url", env.getProperty("SCHEMA_REGISTRY_URL", "http://localhost:8081"));
        props.put(KafkaAvroDeserializerConfig.SPECIFIC_AVRO_READER_CONFIG, true);
        return new KafkaConsumer<>(props);
    }

    private KafkaProducer<String, Object> newProducer() {
        Map<String, Object> props = new HashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, env.getRequiredProperty("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, KafkaAvroSerializer.class);
        props.put("schema.registry.url", env.getProperty("SCHEMA_REGISTRY_URL", "http://localhost:8081"));
        return new KafkaProducer<>(props);
    }
}
