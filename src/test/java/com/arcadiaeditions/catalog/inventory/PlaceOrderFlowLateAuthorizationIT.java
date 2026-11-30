package com.arcadiaeditions.catalog.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.http.HttpMethod.POST;

import com.arcadiaeditions.catalog.inventory.config.DockerComposeInitializer;
import com.arcadiaeditions.catalog.inventory.config.TestPaymentsProcessingClientConfiguration.ControllablePaymentsProcessingClient;
import com.arcadiaeditions.catalog.inventory.core.application.ReservationExpiredScheduler;
import com.arcadiaeditions.catalog.inventory.core.domain.ReservationStatus;
import com.arcadiaeditions.catalog.inventory.core.domain.StockReleaseReason;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.InventoryPositionRepository;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.StockReservationRepository;
import com.arcadiaeditions.catalog.inventory.events.avro.StockReleased;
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
 * <p>Not transactional, real Kafka. A fresh orderId carries the C-05 shape (approved fixtures untouched) and is
 * released by the real timer path (payments NO_PAYMENT, earlier expiresAt, expireDueReservations), so the SKU-003
 * counters are asserted as deltas (0,0,0) after every step. The no-op release is shown consumed by a second order
 * released by a PaymentVoidFailed sent after it on the same key (same partition).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class PlaceOrderFlowLateAuthorizationIT {

    private static final String STOCK_RELEASED_TOPIC = "catalog-inventory.stock-released.event.avro.v1";
    private static final String STOCK_CONFIRMED_TOPIC = "catalog-inventory.stock-reservation-confirmed.event.avro.v1";
    private static final String PAYMENT_VOID_FAILED_TOPIC = "payments-processing.payment-void-failed.event.avro.v1";
    private static final Instant DUE = Instant.parse("2026-10-14T09:00:00Z");

    @Autowired
    WebApplicationContext context;

    @Autowired
    StockReservationRepository reservations;

    @Autowired
    InventoryPositionRepository positions;

    @Autowired
    ReservationExpiredScheduler scheduler;

    @Autowired
    ControllablePaymentsProcessingClient payments;

    @Autowired
    Environment env;

    @Test
    void lateAuthorizationIsNotHeldAndReleaseIsNoOp() {
        WebTestClient client =
                MockMvcWebTestClient.bindToApplicationContext(context).build();
        String orderId = "ORD-LATE-" + UUID.randomUUID();
        String signalOrderId = "ORD-LATE-SIGNAL-" + UUID.randomUUID();
        payments.control(orderId);

        try (KafkaConsumer<String, Object> consumer = newConsumer();
                KafkaProducer<String, Object> producer = newProducer()) {
            consumer.subscribe(List.of(STOCK_RELEASED_TOPIC, STOCK_CONFIRMED_TOPIC));
            consumer.poll(Duration.ofSeconds(2));

            int[] before = counters("SKU-003");

            // C-05 shape: SKU-003 x1, RESERVED, then released by the timer (NO_PAYMENT, deadline passed)
            reserve(client, orderId, "SKU-003", 1);
            assertDelta(before, counters("SKU-003"), -1, 1, 0);
            makeDue(orderId);
            assertTrue(scheduler.expireDueReservations().contains(orderId));
            StockReleased released = awaitStockReleased(consumer, orderId, null, Duration.ofSeconds(60));
            assertEquals(
                    com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.RESERVATION_EXPIRED,
                    released.getReason());
            var lines = reservations.findByOrderId(orderId);
            assertEquals(1, lines.size());
            Instant releasedAt = lines.get(0).getReleasedAt();
            assertNotNull(releasedAt);
            assertDelta(before, counters("SKU-003"), 0, 0, 0);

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
            assertDelta(before, counters("SKU-003"), 0, 0, 0);

            // the void of the late authorization fails: releaseStock is a no-op
            sendVoidFailed(producer, orderId, orderId);
            // positive signal: a second order released by a PaymentVoidFailed sent after it on the same key (same
            // partition) is released only once the first message was consumed
            reserve(client, signalOrderId, "SKU-003", 1);
            sendVoidFailed(producer, orderId, signalOrderId);
            StockReleased signal = awaitStockReleased(consumer, signalOrderId, orderId, Duration.ofSeconds(60));
            assertEquals(
                    com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.PAYMENT_VOID_FAILED,
                    signal.getReason());
            assertNothingPublished(consumer, orderId, Duration.ofSeconds(5));
            assertLinesUnchanged(orderId, releasedAt);
            assertDelta(before, counters("SKU-003"), 0, 0, 0);
        } finally {
            // leave no RESERVED line behind if an assertion failed before the signal order was released
            if (reservations.findByOrderId(signalOrderId).stream()
                    .anyMatch(r -> r.getStatus() == ReservationStatus.RESERVED)) {
                payments.control(signalOrderId);
                makeDue(signalOrderId);
                scheduler.expireDueReservations();
            }
            payments.reset();
        }
    }

    private void makeDue(String orderId) {
        var rows = reservations.findByOrderId(orderId);
        rows.forEach(r -> r.setExpiresAt(DUE));
        reservations.saveAll(rows);
    }

    private void sendVoidFailed(KafkaProducer<String, Object> producer, String key, String orderId) {
        PaymentVoidFailed message = new PaymentVoidFailed();
        message.setOrderId(orderId);
        message.setReason("void_window_closed");
        producer.send(new ProducerRecord<>(PAYMENT_VOID_FAILED_TOPIC, key, message));
        producer.flush();
    }

    private void reserve(WebTestClient client, String orderId, String sku, int quantity) {
        client.method(POST)
                .uri("/api/inventory/reservations/reserve")
                .accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                    {"orderId":"%s","items":[{"sku":"%s","quantity":%d}]}
                    """.formatted(orderId, sku, quantity))
                .exchange()
                .expectStatus()
                .isEqualTo(201)
                .expectBody()
                .jsonPath("$.outcome")
                .isEqualTo("RESERVED");
    }

    private int[] counters(String sku) {
        var p = positions.findBySku(sku).orElseThrow();
        return new int[] {p.getAvailableQuantity(), p.getReservedQuantity(), p.getSoldQuantity()};
    }

    private static void assertDelta(int[] before, int[] now, int available, int reserved, int sold) {
        assertEquals(before[0] + available, now[0], "available");
        assertEquals(before[1] + reserved, now[1], "reserved");
        assertEquals(before[2] + sold, now[2], "sold");
    }

    /** Waits for StockReleased of orderId; any event for forbiddenOrderId (when given) meanwhile fails the test. */
    private static StockReleased awaitStockReleased(
            KafkaConsumer<String, Object> consumer, String orderId, String forbiddenOrderId, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(500))) {
                if (record.value() instanceof GenericRecord event) {
                    String id = String.valueOf(event.get("orderId"));
                    assertFalse(id.equals(forbiddenOrderId), "unexpected event on " + record.topic() + " for " + id);
                    if (record.value() instanceof StockReleased released && orderId.equals(id)) {
                        return released;
                    }
                }
            }
        }
        throw new AssertionError("StockReleased for " + orderId + " not consumed from " + STOCK_RELEASED_TOPIC);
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
                assertFalse(ours, "unexpected event on " + record.topic() + " for " + orderId);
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
        props.put("schema.registry.url", env.getProperty("SCHEMA_REGISTRY_URL", "http://localhost:8281"));
        props.put(KafkaAvroDeserializerConfig.SPECIFIC_AVRO_READER_CONFIG, true);
        return new KafkaConsumer<>(props);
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
