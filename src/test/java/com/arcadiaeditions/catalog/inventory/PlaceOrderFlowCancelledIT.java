package com.arcadiaeditions.catalog.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.http.HttpMethod.POST;

import com.arcadiaeditions.catalog.inventory.config.DockerComposeInitializer;
import com.arcadiaeditions.catalog.inventory.core.domain.ReservationStatus;
import com.arcadiaeditions.catalog.inventory.core.domain.StockReleaseReason;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.InventoryPositionRepository;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.StockReservationRepository;
import com.arcadiaeditions.catalog.inventory.events.avro.StockReleased;
import com.arcadiaeditions.payments.processing.events.avro.PaymentDeclined;
import com.arcadiaeditions.payments.processing.events.avro.PaymentRetryExhausted;
import com.arcadiaeditions.payments.processing.events.avro.PaymentVoidFailed;
import com.arcadiaeditions.payments.processing.events.avro.PaymentVoided;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroDeserializerConfig;
import io.confluent.kafka.serializers.KafkaAvroSerializer;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.avro.specific.SpecificRecord;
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
 * place-order-flow, catalog side, orderCancelled: a payment failure message releases the stock of the order
 * (releaseStock, C-12 shape for PaymentVoidFailed) and publishes StockReleased with the event type as reason.
 *
 * <p>Not transactional, real Kafka: the payments message is produced to its topic the way the payments service
 * would, the consumer adapter reacts, and the event leaves through the outbox after commit. Fresh orderIds, counters
 * as deltas, so the approved fixtures stay untouched. Helpers are reusable for the other causes (T-18).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class PlaceOrderFlowCancelledIT {

    private static final String STOCK_RELEASED_TOPIC = "catalog-inventory.stock-released.event.avro.v1";
    private static final String PAYMENT_VOID_FAILED_TOPIC = "payments-processing.payment-void-failed.event.avro.v1";

    @Autowired
    WebApplicationContext context;

    @Autowired
    InventoryPositionRepository positions;

    @Autowired
    StockReservationRepository reservations;

    @Autowired
    Environment env;

    @Test
    void voidFailed() {
        WebTestClient client =
                MockMvcWebTestClient.bindToApplicationContext(context).build();
        String orderId = "ORD-CANCEL-" + UUID.randomUUID();

        try (KafkaConsumer<String, Object> consumer = newConsumer();
                KafkaProducer<String, Object> producer = newProducer()) {
            consumer.subscribe(List.of(STOCK_RELEASED_TOPIC));
            consumer.poll(Duration.ofSeconds(2));

            // C-12 shape: SKU-003 x1, CONFIRMED
            int[] before = counters("SKU-003");
            reserveAndConfirm(client, orderId, "SKU-003", 1);
            assertDelta(before, counters("SKU-003"), -1, 0, 1);

            PaymentVoidFailed message = new PaymentVoidFailed();
            message.setOrderId(orderId);
            message.setReason("void_window_closed");
            producer.send(new ProducerRecord<>(PAYMENT_VOID_FAILED_TOPIC, orderId, message));
            producer.flush();

            StockReleased released = awaitStockReleased(consumer, orderId, Duration.ofSeconds(60));
            assertEquals(
                    com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.PAYMENT_VOID_FAILED,
                    released.getReason());
            assertNotNull(released.getReleasedAt());
            assertEquals(1, released.getItems().size());
            assertEquals("SKU-003", released.getItems().get(0).getSku().toString());

            var saved = reservations.findByOrderId(orderId);
            assertEquals(1, saved.size());
            saved.forEach(r -> {
                assertEquals(ReservationStatus.RELEASED, r.getStatus());
                assertEquals(StockReleaseReason.PAYMENT_VOID_FAILED, r.getReleaseReason());
                assertNotNull(r.getReleasedAt());
            });
            // stock back in the pool: counters as before the order
            assertDelta(before, counters("SKU-003"), 0, 0, 0);

            // redelivery: no second StockReleased, nothing changes
            producer.send(new ProducerRecord<>(PAYMENT_VOID_FAILED_TOPIC, orderId, message));
            producer.flush();
            assertNoStockReleased(consumer, orderId, Duration.ofSeconds(10));
            assertDelta(before, counters("SKU-003"), 0, 0, 0);
            assertEquals(1, reservations.findByOrderId(orderId).size());
        }
    }

    @Test
    void declined() {
        PaymentDeclined message = new PaymentDeclined();
        message.setOrderId("");
        releasedByCause(
                "payments-processing.payment-declined.event.avro.v1",
                false,
                id -> {
                    message.setOrderId(id);
                    message.setReason("card_declined");
                    return message;
                },
                com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.PAYMENT_DECLINED,
                StockReleaseReason.PAYMENT_DECLINED);
    }

    @Test
    void retryExhausted() {
        PaymentRetryExhausted message = new PaymentRetryExhausted();
        releasedByCause(
                "payments-processing.payment-retry-exhausted.event.avro.v1",
                false,
                id -> {
                    message.setOrderId(id);
                    message.setAttemptCount(3);
                    return message;
                },
                com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.PAYMENT_RETRY_EXHAUSTED,
                StockReleaseReason.PAYMENT_RETRY_EXHAUSTED);
    }

    @Test
    void voided() {
        PaymentVoided message = new PaymentVoided();
        releasedByCause(
                "payments-processing.payment-voided.event.avro.v1",
                true,
                id -> {
                    message.setOrderId(id);
                    return message;
                },
                com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.PAYMENT_VOIDED,
                StockReleaseReason.PAYMENT_VOIDED);
    }

    /** SKU-003 x1: RESERVED (C-02/C-07/C-08 shape) or CONFIRMED (C-04/C-09/C-12 shape), then the payments message. */
    private void releasedByCause(
            String topic,
            boolean confirmed,
            java.util.function.Function<String, SpecificRecord> payload,
            com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason eventReason,
            StockReleaseReason reason) {
        WebTestClient client =
                MockMvcWebTestClient.bindToApplicationContext(context).build();
        String orderId = "ORD-CANCEL-" + UUID.randomUUID();

        try (KafkaConsumer<String, Object> consumer = newConsumer();
                KafkaProducer<String, Object> producer = newProducer()) {
            consumer.subscribe(List.of(STOCK_RELEASED_TOPIC));
            consumer.poll(Duration.ofSeconds(2));

            int[] before = counters("SKU-003");
            if (confirmed) {
                reserveAndConfirm(client, orderId, "SKU-003", 1);
                assertDelta(before, counters("SKU-003"), -1, 0, 1);
            } else {
                reserve(client, orderId, "SKU-003", 1);
                assertDelta(before, counters("SKU-003"), -1, 1, 0);
            }

            producer.send(new ProducerRecord<>(topic, orderId, payload.apply(orderId)));
            producer.flush();

            StockReleased released = awaitStockReleased(consumer, orderId, Duration.ofSeconds(60));
            assertEquals(eventReason, released.getReason());
            assertNotNull(released.getReleasedAt());
            assertEquals(1, released.getItems().size());
            assertEquals("SKU-003", released.getItems().get(0).getSku().toString());

            var saved = reservations.findByOrderId(orderId);
            assertEquals(1, saved.size());
            saved.forEach(r -> {
                assertEquals(ReservationStatus.RELEASED, r.getStatus());
                assertEquals(reason, r.getReleaseReason());
                assertNotNull(r.getReleasedAt());
            });
            assertDelta(before, counters("SKU-003"), 0, 0, 0);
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

    private void reserveAndConfirm(WebTestClient client, String orderId, String sku, int quantity) {
        reserve(client, orderId, sku, quantity);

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
                .isEqualTo("CONFIRMED");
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
                boolean second =
                        record.value() instanceof StockReleased event && orderId.contentEquals(event.getOrderId());
                assertTrue(!second, "second StockReleased for " + orderId);
            }
        }
    }

    private KafkaConsumer<String, Object> newConsumer() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, env.getRequiredProperty("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "t17-" + UUID.randomUUID());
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
