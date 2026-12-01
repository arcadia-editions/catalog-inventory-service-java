package com.arcadiaeditions.catalog.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.http.HttpMethod.POST;

import com.arcadiaeditions.catalog.inventory.config.DockerComposeInitializer;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.InventoryPositionRepository;
import com.arcadiaeditions.catalog.inventory.events.avro.StockReservationConfirmed;
import com.arcadiaeditions.catalog.inventory.events.avro.StockReservationConfirmedItem;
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
 * place-order-flow, catalog side: reserveStock -> RESERVED, confirmStockReservation -> CONFIRMED and
 * StockReservationConfirmed published (T-11, ADR 0003 outbox, ADR 0004 Confluent Avro).
 *
 * <p>Not transactional: the event leaves only after commit, so the test waits for it on the topic. Fresh orderId, so
 * the shared database keeps the approved fixtures untouched (counters are asserted as deltas).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class PlaceOrderFlowCompletedIT {

    private static final String TOPIC = "catalog-inventory.stock-reservation-confirmed.event.avro.v1";

    @Autowired
    WebApplicationContext context;

    @Autowired
    InventoryPositionRepository positions;

    @Autowired
    Environment env;

    @Test
    void reservedThenConfirmedPublishesStockReservationConfirmed() {
        WebTestClient client =
                MockMvcWebTestClient.bindToApplicationContext(context).build();
        String orderId = "ORD-FLOW-" + UUID.randomUUID();

        try (KafkaConsumer<String, Object> consumer = newConsumer()) {
            consumer.subscribe(List.of(TOPIC));
            consumer.poll(Duration.ofSeconds(2));

            int[] before = counters("SKU-002");
            int[] before3 = counters("SKU-003");

            client.method(POST)
                    .uri("/api/inventory/reservations/reserve")
                    .accept(MediaType.APPLICATION_JSON)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("""
                        {"orderId":"%s","items":[{"sku":"SKU-002","quantity":2},{"sku":"SKU-003","quantity":1}]}
                        """.formatted(orderId))
                    .exchange()
                    .expectStatus()
                    .isEqualTo(201)
                    .expectBody()
                    .jsonPath("$.outcome")
                    .isEqualTo("RESERVED")
                    .jsonPath("$.reserved.orderId")
                    .isEqualTo(orderId)
                    .jsonPath("$.reserved.reservations.length()")
                    .isEqualTo(2);

            assertDelta(before, counters("SKU-002"), -2, 2, 0);
            assertDelta(before3, counters("SKU-003"), -1, 1, 0);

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
                    .isEqualTo("CONFIRMED")
                    .jsonPath("$.confirmed.orderId")
                    .isEqualTo(orderId)
                    .jsonPath("$.confirmed.confirmedAt")
                    .isNotEmpty();

            assertDelta(before, counters("SKU-002"), -2, 0, 2);
            assertDelta(before3, counters("SKU-003"), -1, 0, 1);

            StockReservationConfirmed event = awaitEvent(consumer, orderId, Duration.ofSeconds(30));
            assertEquals(orderId, event.getOrderId().toString());
            assertNotNull(event.getConfirmedAt());
            Map<String, Integer> items = new HashMap<>();
            for (StockReservationConfirmedItem item : event.getItems()) {
                items.put(item.getSku().toString(), item.getQuantity());
            }
            assertEquals(Map.of("SKU-002", 2, "SKU-003", 1), items);
        }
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

    private static StockReservationConfirmed awaitEvent(
            KafkaConsumer<String, Object> consumer, String orderId, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(500))) {
                if (record.value() instanceof StockReservationConfirmed event
                        && orderId.contentEquals(event.getOrderId())) {
                    return event;
                }
            }
        }
        throw new AssertionError("StockReservationConfirmed for " + orderId + " not consumed from " + TOPIC);
    }

    private KafkaConsumer<String, Object> newConsumer() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, env.getRequiredProperty("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "t11-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, KafkaAvroDeserializer.class);
        props.put("schema.registry.url", env.getProperty("SCHEMA_REGISTRY_URL", "http://localhost:8281"));
        props.put(KafkaAvroDeserializerConfig.SPECIFIC_AVRO_READER_CONFIG, true);
        return new KafkaConsumer<>(props);
    }
}
