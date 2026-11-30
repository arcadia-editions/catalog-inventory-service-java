package com.arcadiaeditions.catalog.inventory.core.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

import com.arcadiaeditions.catalog.inventory.config.*;
import com.arcadiaeditions.catalog.inventory.core.application.mappers.*;
import com.arcadiaeditions.catalog.inventory.core.domain.*;
import com.arcadiaeditions.catalog.inventory.core.inbound.*;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.*;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.*;
import com.arcadiaeditions.catalog.inventory.infrastructure.jpa.inmemory.*;
import java.time.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Acceptance Test for InventoryBackofficeService.
 */
class InventoryBackofficeServiceTest {

    private final Logger log = LoggerFactory.getLogger(getClass());

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();
    InventoryBackofficeServiceImpl inventoryBackofficeService = context.inventoryBackofficeService();

    InventoryPositionRepositoryInMemory inventoryPositionRepository = context.inventoryPositionRepository();

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    @Test
    void createInventoryPositionTest() {
        var input = new CreateInventoryPositionInput();
        input.setSku("SKU-099");
        input.setInitialQuantity(25);
        var inventoryPosition = inventoryBackofficeService.createInventoryPosition(input);
        assertNotNull(inventoryPosition.getId());
        assertTrue(inventoryPositionRepository.containsEntity(inventoryPosition));
        assertEquals("SKU-099", inventoryPosition.getSku());
        assertEquals(25, inventoryPosition.getAvailableQuantity());
        assertEquals(0, inventoryPosition.getReservedQuantity());
        assertEquals(0, inventoryPosition.getSoldQuantity());
    }

    @Test
    void createInventoryPositionDuplicateSkuThrowsTest() {
        var input = new CreateInventoryPositionInput();
        input.setSku("SKU-001");
        input.setInitialQuantity(5);
        assertThrows(IllegalStateException.class, () -> inventoryBackofficeService.createInventoryPosition(input));
    }

    @Test
    void receiveStockTest() {
        // SKU-001 is 9/0/1 (data.sql A-02)
        var input = new ReceiveStockInput();
        input.setSku("SKU-001");
        input.setQuantity(5);
        input.setReason("restock");
        input.setReference("PO-1");
        var inventoryPosition = inventoryBackofficeService.receiveStock(input);
        assertEquals("SKU-001", inventoryPosition.getSku());
        assertEquals(14, inventoryPosition.getAvailableQuantity());
        assertEquals(0, inventoryPosition.getReservedQuantity());
        assertEquals(1, inventoryPosition.getSoldQuantity());
        var saved = inventoryPositionRepository.findBySku("SKU-001").orElseThrow();
        assertEquals(14, saved.getAvailableQuantity());

        var events = context.getEventsProducerInMemoryContext()
                .inventoryBackofficeEventsProducer()
                .getOnStockReceivedCapturedMessages();
        assertEquals(1, events.size());
        var event = (com.arcadiaeditions.catalog.inventory.events.avro.StockReceived)
                events.get(0).getPayload();
        assertEquals("SKU-001", event.getSku().toString());
        assertEquals(5, event.getQuantity());
        assertEquals(14, event.getAvailableQuantity());
        assertEquals(0, event.getReservedQuantity());
        assertEquals(1, event.getSoldQuantity());
        assertEquals("restock", event.getReason().toString());
        assertEquals("PO-1", event.getReference().toString());
        assertEquals(TestClock.NOW.toString(), event.getReceivedAt().toString());
    }

    @Test
    void receiveStockUnknownSkuThrowsTest() {
        var input = new ReceiveStockInput();
        input.setSku("SKU-404");
        input.setQuantity(5);
        assertThrows(IllegalStateException.class, () -> inventoryBackofficeService.receiveStock(input));
        assertTrue(context.getEventsProducerInMemoryContext()
                .inventoryBackofficeEventsProducer()
                .getOnStockReceivedCapturedMessages()
                .isEmpty());
    }

    @Test
    void adjustStockTest() {
        var input = new AdjustStockInput();
        input.setSku("SKU-001");
        input.setQuantityDelta(-3);
        input.setReason(StockAdjustmentReason.DAMAGED);
        input.setReference("INC-1");
        var inventoryPosition = inventoryBackofficeService.adjustStock(input);
        assertEquals("SKU-001", inventoryPosition.getSku());
        assertEquals(6, inventoryPosition.getAvailableQuantity());
        assertEquals(
                6,
                inventoryPositionRepository.findBySku("SKU-001").orElseThrow().getAvailableQuantity());

        var events = context.getEventsProducerInMemoryContext()
                .inventoryBackofficeEventsProducer()
                .getOnStockAdjustedCapturedMessages();
        assertEquals(1, events.size());
        var event = (com.arcadiaeditions.catalog.inventory.events.avro.StockAdjusted)
                events.get(0).getPayload();
        assertEquals("SKU-001", event.getSku().toString());
        assertEquals(-3, event.getQuantityDelta());
        assertEquals(6, event.getAvailableQuantity());
        assertEquals(0, event.getReservedQuantity());
        assertEquals(1, event.getSoldQuantity());
        assertEquals("DAMAGED", event.getReason().toString());
        assertEquals("INC-1", event.getReference().toString());
        assertEquals(TestClock.NOW.toString(), event.getAdjustedAt().toString());
    }

    @Test
    void adjustStockBelowZeroThrowsTest() {
        var input = new AdjustStockInput();
        input.setSku("SKU-001");
        input.setQuantityDelta(-10);
        input.setReason(StockAdjustmentReason.LOST);
        assertThrows(IllegalStateException.class, () -> inventoryBackofficeService.adjustStock(input));
        assertEquals(
                9,
                inventoryPositionRepository.findBySku("SKU-001").orElseThrow().getAvailableQuantity());
        assertTrue(context.getEventsProducerInMemoryContext()
                .inventoryBackofficeEventsProducer()
                .getOnStockAdjustedCapturedMessages()
                .isEmpty());
    }

    @Test
    void adjustStockUnknownSkuThrowsTest() {
        var input = new AdjustStockInput();
        input.setSku("SKU-404");
        input.setQuantityDelta(1);
        input.setReason(StockAdjustmentReason.FOUND);
        assertThrows(IllegalStateException.class, () -> inventoryBackofficeService.adjustStock(input));
        assertTrue(context.getEventsProducerInMemoryContext()
                .inventoryBackofficeEventsProducer()
                .getOnStockAdjustedCapturedMessages()
                .isEmpty());
    }
}
