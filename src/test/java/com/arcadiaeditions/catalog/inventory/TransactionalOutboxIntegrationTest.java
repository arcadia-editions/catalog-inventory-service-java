package com.arcadiaeditions.catalog.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.arcadiaeditions.catalog.inventory.config.DockerComposeInitializer;
import com.arcadiaeditions.catalog.inventory.core.domain.StockReleaseReason;
import com.arcadiaeditions.catalog.inventory.core.inbound.InventoryService;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.ReleaseStockInput;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.ReserveStockInput;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.ReserveStockItemInput;
import com.arcadiaeditions.catalog.inventory.events.avro.StockReleased;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroDeserializerConfig;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Transactional outbox (ADR 0003, T-29): a command that saves and emits stores the event in event_publication inside
 * the transaction and Kafka sees it only after commit; a rollback stores and publishes nothing.
 *
 * <p>Not transactional itself: the test opens its own transactions. Each case reserves its own stock for a fresh
 * orderId (SKU-002), so the approved fixtures (C-02 included) are not released or otherwise touched.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class TransactionalOutboxIntegrationTest {

    private static final String TOPIC = "catalog-inventory.stock-released.event.avro.v1";

    @Autowired
    InventoryService inventoryService;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    Environment env;

    @Test
    void eventIsStoredInTransactionAndPublishedOnlyAfterCommit() {
        String orderId = reserve();

        try (KafkaConsumer<String, Object> consumer = newConsumer()) {
            consumer.subscribe(List.of(TOPIC));
            consumer.poll(Duration.ofSeconds(2));

            tx.executeWithoutResult(status -> {
                inventoryService.releaseStock(
                        new ReleaseStockInput().setOrderId(orderId).setReason(StockReleaseReason.PAYMENT_DECLINED));

                assertEquals(1, publications(orderId), "event_publication row stored inside the transaction");
                assertFalse(
                        seen(consumer, orderId, Duration.ofSeconds(4)),
                        "nothing on Kafka while the transaction is open");
            });

            assertTrue(seen(consumer, orderId, Duration.ofSeconds(30)), "StockReleased published after commit");
            assertEquals(1, publications(orderId), "row kept after commit");
        }
    }

    @Test
    void rollbackStoresNothingAndPublishesNothing() {
        String orderId = reserve();

        try (KafkaConsumer<String, Object> consumer = newConsumer()) {
            consumer.subscribe(List.of(TOPIC));
            consumer.poll(Duration.ofSeconds(2));

            AtomicBoolean stored = new AtomicBoolean();
            tx.executeWithoutResult(status -> {
                inventoryService.releaseStock(
                        new ReleaseStockInput().setOrderId(orderId).setReason(StockReleaseReason.PAYMENT_DECLINED));
                stored.set(publications(orderId) == 1);
                status.setRollbackOnly();
            });

            assertTrue(stored.get(), "event_publication row existed inside the transaction");
            assertEquals(0, publications(orderId), "no event_publication row after rollback");
            assertFalse(seen(consumer, orderId, Duration.ofSeconds(10)), "nothing published after rollback");
        }
    }

    /** Own reservation for a fresh order: 1 x SKU-002 RESERVED, committed. */
    private String reserve() {
        String orderId = "ORD-OUTBOX-" + UUID.randomUUID();
        inventoryService.reserveStock(new ReserveStockInput()
                .setOrderId(orderId)
                .addItems(new ReserveStockItemInput().setSku("SKU-002").setQuantity(1)));
        return orderId;
    }

    private int publications(String orderId) {
        return jdbc.queryForObject(
                "select count(*) from event_publication where serialized_event like ?",
                Integer.class,
                "%" + orderId + "%");
    }

    private static boolean seen(KafkaConsumer<String, Object> consumer, String orderId, Duration window) {
        long deadline = System.nanoTime() + window.toNanos();
        while (System.nanoTime() < deadline) {
            for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(500))) {
                if (record.value() instanceof StockReleased event && orderId.contentEquals(event.getOrderId())) {
                    return true;
                }
            }
        }
        return false;
    }

    private KafkaConsumer<String, Object> newConsumer() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, env.getRequiredProperty("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "t29-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, KafkaAvroDeserializer.class);
        props.put("schema.registry.url", env.getProperty("SCHEMA_REGISTRY_URL", "http://localhost:8081"));
        props.put(KafkaAvroDeserializerConfig.SPECIFIC_AVRO_READER_CONFIG, true);
        return new KafkaConsumer<>(props);
    }
}
