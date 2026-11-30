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
        assertThrows(RuntimeException.class, () -> inventoryBackofficeService.createInventoryPosition(input));
    }

    @Test
    void receiveStockTest() { // TODO: implement this test
    }

    @Test
    void adjustStockTest() { // TODO: implement this test
    }
}
