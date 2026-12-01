package com.arcadiaeditions.catalog.inventory.infrastructure.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.arcadiaeditions.catalog.inventory.asyncapi.provider.DefaultInventoryBackofficeEventsProducer;
import com.arcadiaeditions.catalog.inventory.asyncapi.provider.DefaultInventoryEventsProducer;
import com.arcadiaeditions.catalog.inventory.config.DockerComposeInitializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.stream.config.BindingProperties;
import org.springframework.cloud.stream.config.BindingServiceProperties;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

/**
 * Bindings for the outbox producers (T-08, ADR 0003, ADR 0004); payments consumers are Spring Kafka listeners, not
 * bound by SCS (T-39, ADR 0006).
 *
 * <p>Producer binding names come from the generated producers' fields. This checks destinations and the Confluent
 * serializer config the binder will use. It does not publish or consume a message.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class StreamBindingsIntegrationTest {

    @Autowired
    BindingServiceProperties bindings;

    @Autowired
    Environment environment;

    @Autowired
    DefaultInventoryEventsProducer inventoryEventsProducer;

    @Autowired
    DefaultInventoryBackofficeEventsProducer inventoryBackofficeEventsProducer;

    @Test
    void bindingsUseAsyncApiAddressesConfluentAvroAndStringKeys() {
        // consumers are Spring Kafka listeners (ADR 0006): no SCS function is bound
        assertNull(environment.getProperty("spring.cloud.function.definition"));
        assertEquals("false", environment.getProperty("spring.cloud.stream.function.autodetect"));
        assertTrue(
                bindings.getBindings().keySet().stream().noneMatch(name -> name.endsWith("-in-0")),
                () -> "SCS consumer bindings: " + bindings.getBindings().keySet());
        String legacyDefinition = environment.getProperty("spring.cloud.stream.function.definition");
        assertTrue(legacyDefinition == null || !legacyDefinition.contains("on-customer-event"));
        assertFalse(bindings.getBindings().containsKey("on-customer-event-out"));

        assertProducer(
                inventoryEventsProducer.onStockReleasedBindingName, "catalog-inventory.stock-released.event.avro.v1");
        assertProducer(
                inventoryEventsProducer.onStockReservationConfirmedBindingName,
                "catalog-inventory.stock-reservation-confirmed.event.avro.v1");
        assertProducer(
                inventoryBackofficeEventsProducer.onStockReceivedBindingName,
                "catalog-inventory.stock-received.event.avro.v1");
        assertProducer(
                inventoryBackofficeEventsProducer.onStockAdjustedBindingName,
                "catalog-inventory.stock-adjusted.event.avro.v1");

        assertEquals(
                "org.apache.kafka.common.serialization.StringSerializer",
                environment.getProperty("spring.kafka.producer.key-serializer"));
        assertEquals(
                "io.confluent.kafka.serializers.KafkaAvroSerializer",
                environment.getProperty("spring.kafka.producer.value-serializer"));
        assertEquals(
                "org.apache.kafka.common.serialization.StringDeserializer",
                environment.getProperty("spring.kafka.consumer.key-deserializer"));
        assertEquals(
                "org.springframework.kafka.support.serializer.ErrorHandlingDeserializer",
                environment.getProperty("spring.kafka.consumer.value-deserializer"));
        assertEquals(
                "io.confluent.kafka.serializers.KafkaAvroDeserializer",
                environment.getProperty("spring.kafka.consumer.properties.spring.deserializer.value.delegate.class"));
        assertEquals("catalog_inventory", environment.getProperty("spring.kafka.consumer.group-id"));
        assertEquals("earliest", environment.getProperty("spring.kafka.consumer.auto-offset-reset"));
        // the registry URL exported by DockerComposeInitializer (test stack on 8281; Testcontainers maps it)
        assertEquals(
                environment.getProperty("SCHEMA_REGISTRY_URL", "http://localhost:8281"),
                environment.getProperty("spring.kafka.properties.schema.registry.url"));
        assertEquals("true", environment.getProperty("spring.kafka.properties.specific.avro.reader"));
        assertNull(environment.getProperty("spring.kafka.properties.value.subject.name.strategy"));
    }

    private void assertProducer(String bindingName, String destination) {
        BindingProperties binding = bindings.getBindings().get(bindingName);
        assertNotNull(binding, bindingName);
        assertEquals(destination, binding.getDestination(), bindingName);
        assertTrue(binding.getProducer().isUseNativeEncoding(), bindingName);
    }
}
