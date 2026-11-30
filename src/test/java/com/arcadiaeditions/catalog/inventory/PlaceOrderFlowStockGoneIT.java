package com.arcadiaeditions.catalog.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.http.HttpMethod.POST;

import com.arcadiaeditions.catalog.inventory.config.DockerComposeInitializer;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.InventoryPositionRepository;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.StockReservationRepository;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroDeserializerConfig;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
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
 * place-order-flow stockGone, catalog side (T-13): reserveStock for SKU-004 (C-13, 0 available) answers UNAVAILABLE,
 * leaves no StockReservation row and does not change the SKU-004 counters.
 *
 * <p>The Kafka assertion is only that a fresh group, reading the stock-reservation-confirmed and stock-released topics
 * from the earliest offset, consumes no record whose value contains this orderId during the wait. The orderId is
 * fresh, so other orders' records do not match. It does not speak for other topics.
 *
 * <p>Not transactional: fresh orderId, counters asserted as deltas.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class PlaceOrderFlowStockGoneIT {

    private static final List<String> TOPICS = List.of(
            "catalog-inventory.stock-reservation-confirmed.event.avro.v1",
            "catalog-inventory.stock-released.event.avro.v1");

    @Autowired
    WebApplicationContext context;

    @Autowired
    InventoryPositionRepository positions;

    @Autowired
    StockReservationRepository reservations;

    @Autowired
    Environment env;

    @Test
    void reserveStockOfSoldOutSkuIsUnavailableWithNoSideEffects() {
        WebTestClient client =
                MockMvcWebTestClient.bindToApplicationContext(context).build();
        String orderId = "ORD-GONE-" + UUID.randomUUID();

        try (KafkaConsumer<String, Object> consumer = newConsumer()) {
            consumer.subscribe(TOPICS);
            consumer.poll(Duration.ofSeconds(2));

            int[] before = counters("SKU-004");

            client.method(POST)
                    .uri("/api/inventory/reservations/reserve")
                    .accept(MediaType.APPLICATION_JSON)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("""
                        {"orderId":"%s","items":[{"sku":"SKU-004","quantity":1}]}
                        """.formatted(orderId))
                    .exchange()
                    .expectStatus()
                    .isEqualTo(201)
                    .expectBody()
                    .jsonPath("$.outcome")
                    .isEqualTo("UNAVAILABLE")
                    .jsonPath("$.reserved")
                    .doesNotExist()
                    .jsonPath("$.unavailable.orderId")
                    .isEqualTo(orderId)
                    .jsonPath("$.unavailable.unavailableItems.length()")
                    .isEqualTo(1)
                    .jsonPath("$.unavailable.unavailableItems[0].sku")
                    .isEqualTo("SKU-004")
                    .jsonPath("$.unavailable.unavailableItems[0].requestedQuantity")
                    .isEqualTo(1)
                    .jsonPath("$.unavailable.unavailableItems[0].availableQuantity")
                    .isEqualTo(0);

            assertTrue(reservations.findByOrderId(orderId).isEmpty(), "no StockReservation row");
            int[] now = counters("SKU-004");
            assertEquals(before[0], now[0], "available");
            assertEquals(before[1], now[1], "reserved");
            assertEquals(before[2], now[2], "sold");

            assertFalse(eventSeen(consumer, orderId, Duration.ofSeconds(8)), "no event published for " + orderId);
        }
    }

    private int[] counters(String sku) {
        var p = positions.findBySku(sku).orElseThrow();
        return new int[] {p.getAvailableQuantity(), p.getReservedQuantity(), p.getSoldQuantity()};
    }

    private static boolean eventSeen(KafkaConsumer<String, Object> consumer, String orderId, Duration window) {
        long deadline = System.nanoTime() + window.toNanos();
        while (System.nanoTime() < deadline) {
            for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(500))) {
                if (String.valueOf(record.value()).contains(orderId)) {
                    return true;
                }
            }
        }
        return false;
    }

    private KafkaConsumer<String, Object> newConsumer() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, env.getRequiredProperty("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "t13-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, KafkaAvroDeserializer.class);
        props.put("schema.registry.url", env.getProperty("SCHEMA_REGISTRY_URL", "http://localhost:8281"));
        props.put(KafkaAvroDeserializerConfig.SPECIFIC_AVRO_READER_CONFIG, true);
        return new KafkaConsumer<>(props);
    }
}
