package com.arcadiaeditions.catalog.inventory.core.application;

import static org.junit.jupiter.api.Assertions.*;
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
 * Acceptance Test for InventoryService.
 */
class InventoryServiceTest {

    private final Logger log = LoggerFactory.getLogger(getClass());

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();
    InventoryServiceImpl inventoryService = context.inventoryService();

    StockReservationRepositoryInMemory stockReservationRepository = context.stockReservationRepository();

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    @Test
    void holdsTheFixedTestClock() {
        var fixed = Clock.fixed(Instant.parse("2026-10-14T10:00:00Z"), ZoneOffset.UTC);
        assertEquals(fixed, inventoryService.clock());
    }

    @Test
    void reserveStockTest() {
        var positions = context.inventoryPositionRepository();
        var input = new ReserveStockInput()
                .setOrderId("ORD-NEW")
                .setItems(java.util.List.of(
                        new ReserveStockItemInput().setSku("SKU-002").setQuantity(2),
                        new ReserveStockItemInput().setSku("SKU-003").setQuantity(1),
                        new ReserveStockItemInput().setSku("SKU-002").setQuantity(3)));

        var result = inventoryService.reserveStock(input);

        var now = TestClock.NOW;
        var expires = now.plus(Duration.ofMinutes(10));
        assertEquals(ReserveStockOutcome.RESERVED, result.getOutcome());
        assertNull(result.getUnavailable());
        assertEquals("ORD-NEW", result.getReserved().getOrderId());
        assertEquals(expires, result.getReserved().getExpiresAt());
        var lines = result.getReserved().getReservations();
        assertEquals(3, lines.size());
        assertEquals(
                3,
                lines.stream()
                        .map(StockReservedLine::getReservationId)
                        .distinct()
                        .count());
        lines.forEach(l -> {
            assertEquals(now, l.getReservedAt());
            assertEquals(7, java.util.UUID.fromString(l.getReservationId()).version());
        });

        var saved = stockReservationRepository.findByOrderId("ORD-NEW");
        assertEquals(3, saved.size());
        saved.forEach(r -> {
            assertEquals(ReservationStatus.RESERVED, r.getStatus());
            assertEquals(now, r.getReservedAt());
            assertEquals(expires, r.getExpiresAt());
        });
        assertEquals(
                java.util.List.of(2, 1, 3),
                saved.stream().map(StockReservation::getQuantity).toList());

        var sku2 = positions.findBySku("SKU-002").orElseThrow();
        assertEquals(97 - 5, sku2.getAvailableQuantity());
        assertEquals(3 + 5, sku2.getReservedQuantity());
        assertEquals(0, sku2.getSoldQuantity());
        var sku3 = positions.findBySku("SKU-003").orElseThrow();
        assertEquals(8 - 1, sku3.getAvailableQuantity());
        assertEquals(1 + 1, sku3.getReservedQuantity());
        assertEquals(1, sku3.getSoldQuantity());
    }

    @Test
    void reserveStockOrderWithReservationsThrowsTest() {
        var input = new ReserveStockInput()
                .setOrderId("ORD-002")
                .setItems(java.util.List.of(
                        new ReserveStockItemInput().setSku("SKU-002").setQuantity(1)));

        assertThrows(IllegalStateException.class, () -> inventoryService.reserveStock(input));
        assertEquals(
                97,
                context.inventoryPositionRepository()
                        .findBySku("SKU-002")
                        .orElseThrow()
                        .getAvailableQuantity());
    }

    @Test
    void releaseStockTest() { // TODO: implement this test
    }

    @Test
    void expireReservationTest() { // TODO: implement this test
    }

    @Test
    void confirmStockReservationTest() { // TODO: implement this test
    }
}
