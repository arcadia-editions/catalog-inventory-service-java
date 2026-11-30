package com.arcadiaeditions.catalog.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.http.HttpMethod.POST;

import com.arcadiaeditions.catalog.inventory.config.DockerComposeInitializer;
import com.arcadiaeditions.catalog.inventory.core.application.ReservationExpiredScheduler;
import com.arcadiaeditions.catalog.inventory.core.domain.ReservationStatus;
import com.arcadiaeditions.catalog.inventory.core.domain.StockReleaseReason;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.InventoryPositionRepository;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.StockReservationRepository;
import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentStatusResult;
import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentsProcessingClient;
import com.arcadiaeditions.catalog.inventory.events.avro.StockReleased;
import com.arcadiaeditions.catalog.inventory.infrastructure.payments.inmemory.PaymentsProcessingClientStub;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroDeserializerConfig;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.servlet.client.MockMvcWebTestClient;
import org.springframework.web.context.WebApplicationContext;

/**
 * place-order-flow, catalog side, reservation expired: one tick of the ReservationExpired timer
 * (expireDueReservations) releases RESERVED lines past their deadline only when payments answers NO_PAYMENT, with
 * StockReleased RESERVATION_EXPIRED; STARTED releases nothing; a reservation before its deadline (C-02) is untouched.
 *
 * <p>Not transactional, real Kafka. Own orders (fresh orderIds, SKU-003 counters as deltas) are reserved through the
 * API and given an earlier expiresAt through the repository, so the approved fixtures are not mutated (C-11 is not
 * consumed). Payments is a test double: the orders of this test are answered by the in-memory stub, every other order
 * (C-11, RESERVED rows other ITs left committed) answers STARTED, so the tick does nothing to them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class PlaceOrderFlowReservationExpiredIT {

    private static final String STOCK_RELEASED_TOPIC = "catalog-inventory.stock-released.event.avro.v1";
    private static final PaymentsProcessingClientStub STUB = new PaymentsProcessingClientStub();
    private static final Set<String> MINE = ConcurrentHashMap.newKeySet();

    @TestConfiguration
    static class PaymentsDouble {
        @Bean
        @Primary
        PaymentsProcessingClient paymentsProcessingClient() {
            return orderId -> MINE.contains(orderId)
                    ? STUB.getPaymentStatus(orderId)
                    : new PaymentStatusResult.PaymentStartedResult(orderId, "AUTHORIZATION_REQUESTED");
        }
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    InventoryPositionRepository positions;

    @Autowired
    StockReservationRepository reservations;

    @Autowired
    ReservationExpiredScheduler scheduler;

    @Autowired
    Environment env;

    @Test
    void noPaymentReleasesAndStartedDoesNot() {
        WebTestClient client =
                MockMvcWebTestClient.bindToApplicationContext(context).build();
        String expiring = "ORD-EXP-" + UUID.randomUUID();
        String started = "ORD-EXP-" + UUID.randomUUID();
        MINE.add(expiring);
        MINE.add(started);
        STUB.givenPaymentStarted(started, "AUTHORIZATION_REQUESTED");

        try (KafkaConsumer<String, Object> consumer = newConsumer()) {
            consumer.subscribe(List.of(STOCK_RELEASED_TOPIC));
            consumer.poll(Duration.ofSeconds(2));

            int[] before = counters("SKU-003");
            reserve(client, expiring, "SKU-003", 1);
            reserve(client, started, "SKU-003", 1);
            assertDelta(before, counters("SKU-003"), -2, 2, 0);

            // C-02 expires at 10:00:02, after the fixed clock 10:00:00: not due
            assertFalse(reservations.findByOrderId("ORD-002").isEmpty());

            // make both of ours due: deadline before the fixed clock
            Instant due = Instant.parse("2026-10-14T09:00:00Z");
            for (String id : List.of(expiring, started)) {
                var rows = reservations.findByOrderId(id);
                rows.forEach(r -> r.setExpiresAt(due));
                reservations.saveAll(rows);
            }

            List<String> fired = scheduler.expireDueReservations();
            assertTrue(fired.contains(expiring));
            assertTrue(fired.contains(started));
            assertFalse(fired.contains("ORD-002"));

            // NO_PAYMENT: released with RESERVATION_EXPIRED
            var released = reservations.findByOrderId(expiring);
            assertEquals(1, released.size());
            released.forEach(r -> {
                assertEquals(ReservationStatus.RELEASED, r.getStatus());
                assertEquals(StockReleaseReason.RESERVATION_EXPIRED, r.getReleaseReason());
                assertNotNull(r.getReleasedAt());
            });
            StockReleased event = awaitStockReleased(consumer, expiring, Duration.ofSeconds(60));
            assertEquals(
                    com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.RESERVATION_EXPIRED,
                    event.getReason());
            assertNotNull(event.getReleasedAt());
            assertEquals(1, event.getItems().size());
            assertEquals("SKU-003", event.getItems().get(0).getSku().toString());

            // STARTED: payment owns the end, nothing changes
            var kept = reservations.findByOrderId(started);
            assertEquals(1, kept.size());
            kept.forEach(r -> {
                assertEquals(ReservationStatus.RESERVED, r.getStatus());
                assertNull(r.getReleasedAt());
                assertNull(r.getReleaseReason());
            });
            assertTrue(STUB.getRequestedOrderIds().contains(started));
            assertDelta(before, counters("SKU-003"), -1, 1, 0);

            // C-02 not due: still RESERVED
            reservations.findByOrderId("ORD-002").forEach(r -> assertEquals(ReservationStatus.RESERVED, r.getStatus()));

            // no event for the STARTED order
            assertNoStockReleased(consumer, started, Duration.ofSeconds(10));

            // cleanup: payments now says NO_PAYMENT, the next tick releases the second order too
            STUB.reset();
            scheduler.expireDueReservations();
            reservations.findByOrderId(started).forEach(r -> assertEquals(ReservationStatus.RELEASED, r.getStatus()));
            assertDelta(before, counters("SKU-003"), 0, 0, 0);
        } finally {
            MINE.remove(expiring);
            MINE.remove(started);
        }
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

    private static StockReleased awaitStockReleased(
            KafkaConsumer<String, Object> consumer, String orderId, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(500))) {
                if (record.value() instanceof StockReleased event && orderId.contentEquals(event.getOrderId())) {
                    return event;
                }
            }
        }
        throw new AssertionError("StockReleased for " + orderId + " not consumed from " + STOCK_RELEASED_TOPIC);
    }

    private static void assertNoStockReleased(KafkaConsumer<String, Object> consumer, String orderId, Duration window) {
        long deadline = System.nanoTime() + window.toNanos();
        while (System.nanoTime() < deadline) {
            for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(500))) {
                boolean found =
                        record.value() instanceof StockReleased event && orderId.contentEquals(event.getOrderId());
                assertFalse(found, "StockReleased for " + orderId);
            }
        }
    }

    private KafkaConsumer<String, Object> newConsumer() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, env.getRequiredProperty("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "t22-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, KafkaAvroDeserializer.class);
        props.put("schema.registry.url", env.getProperty("SCHEMA_REGISTRY_URL", "http://localhost:8081"));
        props.put(KafkaAvroDeserializerConfig.SPECIFIC_AVRO_READER_CONFIG, true);
        return new KafkaConsumer<>(props);
    }
}
