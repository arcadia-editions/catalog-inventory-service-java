package com.arcadiaeditions.catalog.inventory.infrastructure.jpa;

import com.arcadiaeditions.catalog.inventory.core.domain.*;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.InventoryPositionRepository;
import jakarta.persistence.EntityManager;
import java.time.*;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class InventoryPositionRepositoryIntegrationTest extends BaseRepositoryIntegrationTest {

    @Autowired
    EntityManager entityManager;

    @Autowired
    InventoryPositionRepository inventoryPositionRepository;

    @Test
    void findAllTest() {
        var results = inventoryPositionRepository.findAll();
        Assertions.assertFalse(results.isEmpty());
    }

    @Test
    void findByIdTest() {
        var id = 1L;
        var inventoryPosition = inventoryPositionRepository.findById(id).orElseThrow();
        Assertions.assertNotNull(inventoryPosition.getId());
        Assertions.assertNotNull(inventoryPosition.getVersion());
    }

    @Test
    void findBySkuTest() {
        // data.sql C-13: SKU-004, 0 available. id = 1 + (k-1)*50, row 4 is 151.
        var position = inventoryPositionRepository.findBySku("SKU-004").orElseThrow();
        Assertions.assertEquals(151L, position.getId());
        Assertions.assertEquals("SKU-004", position.getSku());
        Assertions.assertEquals(0, position.getAvailableQuantity());
        Assertions.assertEquals(0, position.getReservedQuantity());
        Assertions.assertEquals(0, position.getSoldQuantity());

        // header: unknown sku (SKU-099) has no row
        Assertions.assertTrue(inventoryPositionRepository.findBySku("SKU-099").isEmpty());
    }

    @Test
    void saveTest() {
        InventoryPosition inventoryPosition = new InventoryPosition();
        inventoryPosition.setSku("");
        inventoryPosition.setAvailableQuantity(0);
        inventoryPosition.setReservedQuantity(0);
        inventoryPosition.setSoldQuantity(0);

        // Persist aggregate root
        var created = inventoryPositionRepository.save(inventoryPosition);

        // reloading to get relationships persisted by id
        entityManager.flush();
        entityManager.refresh(created);
        Assertions.assertNotNull(created.getId());
        Assertions.assertNotNull(created.getVersion());
    }

    @Test
    void updateTest() {
        var id = 1L;
        var inventoryPosition = inventoryPositionRepository.findById(id).orElseThrow();
        inventoryPosition.setSku("");
        inventoryPosition.setAvailableQuantity(0);
        inventoryPosition.setReservedQuantity(0);
        inventoryPosition.setSoldQuantity(0);

        inventoryPosition = inventoryPositionRepository.save(inventoryPosition);
        Assertions.assertEquals("", inventoryPosition.getSku());
        Assertions.assertEquals(0, inventoryPosition.getAvailableQuantity());
        Assertions.assertEquals(0, inventoryPosition.getReservedQuantity());
        Assertions.assertEquals(0, inventoryPosition.getSoldQuantity());
    }

    @Test
    void deleteTest() {
        var id = 1L;
        inventoryPositionRepository.deleteById(id);
        var notFound = inventoryPositionRepository.findById(id);
        Assertions.assertFalse(notFound.isPresent());
    }
}
