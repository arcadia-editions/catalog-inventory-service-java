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
    void reserveStockUnavailableTest() {
        var positions = context.inventoryPositionRepository();
        var input = new ReserveStockInput()
                .setOrderId("ORD-NO-STOCK")
                .setItems(java.util.List.of(
                        new ReserveStockItemInput().setSku("SKU-002").setQuantity(2),
                        new ReserveStockItemInput().setSku("SKU-004").setQuantity(1),
                        new ReserveStockItemInput().setSku("SKU-005").setQuantity(2),
                        new ReserveStockItemInput().setSku("SKU-099").setQuantity(3)));

        var result = inventoryService.reserveStock(input);

        assertEquals(ReserveStockOutcome.UNAVAILABLE, result.getOutcome());
        assertNull(result.getReserved());
        assertEquals("ORD-NO-STOCK", result.getUnavailable().getOrderId());
        var items = result.getUnavailable().getUnavailableItems();
        assertEquals(
                java.util.List.of("SKU-004", "SKU-005", "SKU-099"),
                items.stream().map(StockUnavailableLine::getSku).toList());
        assertEquals(
                java.util.List.of(1, 2, 3),
                items.stream().map(StockUnavailableLine::getRequestedQuantity).toList());
        assertEquals(
                java.util.List.of(0, 1, 0),
                items.stream().map(StockUnavailableLine::getAvailableQuantity).toList());

        assertTrue(stockReservationRepository.findByOrderId("ORD-NO-STOCK").isEmpty());
        var sku2 = positions.findBySku("SKU-002").orElseThrow();
        assertEquals(97, sku2.getAvailableQuantity());
        assertEquals(3, sku2.getReservedQuantity());
        var sku5 = positions.findBySku("SKU-005").orElseThrow();
        assertEquals(1, sku5.getAvailableQuantity());
        assertEquals(0, sku5.getReservedQuantity());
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
    void confirmStockReservationTest() {
        var positions = context.inventoryPositionRepository();
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();

        var result = inventoryService.confirmStockReservation(new ConfirmStockReservationInput().setOrderId("ORD-002"));

        var now = TestClock.NOW;
        assertEquals(ConfirmStockReservationOutcome.CONFIRMED, result.getOutcome());
        assertNull(result.getNotHeld());
        assertEquals("ORD-002", result.getConfirmed().getOrderId());
        assertEquals(now, result.getConfirmed().getConfirmedAt());

        var saved = stockReservationRepository.findByOrderId("ORD-002");
        assertEquals(2, saved.size());
        saved.forEach(r -> {
            assertEquals(ReservationStatus.CONFIRMED, r.getStatus());
            assertEquals(now, r.getConfirmedAt());
        });

        var sku2 = positions.findBySku("SKU-002").orElseThrow();
        assertEquals(97, sku2.getAvailableQuantity());
        assertEquals(3 - 2, sku2.getReservedQuantity());
        assertEquals(0 + 2, sku2.getSoldQuantity());
        var sku3 = positions.findBySku("SKU-003").orElseThrow();
        assertEquals(8, sku3.getAvailableQuantity());
        assertEquals(1 - 1, sku3.getReservedQuantity());
        assertEquals(1 + 1, sku3.getSoldQuantity());

        var events = producer.getOnStockReservationConfirmedCapturedMessages();
        assertEquals(1, events.size());
        var event = (com.arcadiaeditions.catalog.inventory.events.avro.StockReservationConfirmed)
                events.get(0).getPayload();
        assertEquals("ORD-002", event.getOrderId().toString());
        assertEquals(now.toString(), event.getConfirmedAt().toString());
        assertEquals(2, event.getItems().size());
        assertEquals(
                java.util.Set.of("SKU-002", "SKU-003"),
                event.getItems().stream().map(i -> i.getSku().toString()).collect(java.util.stream.Collectors.toSet()));
        assertEquals(
                java.util.Set.of(2, 1),
                event.getItems().stream()
                        .map(
                                com.arcadiaeditions.catalog.inventory.events.avro.StockReservationConfirmedItem
                                        ::getQuantity)
                        .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void confirmStockReservationRedeliveryTest() {
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();

        var result = inventoryService.confirmStockReservation(new ConfirmStockReservationInput().setOrderId("ORD-001"));

        assertEquals(ConfirmStockReservationOutcome.CONFIRMED, result.getOutcome());
        assertEquals("ORD-001", result.getConfirmed().getOrderId());
        assertEquals(
                Instant.parse("2026-09-26T13:05:00Z"), result.getConfirmed().getConfirmedAt());
        var line = stockReservationRepository.findByOrderId("ORD-001").get(0);
        assertEquals(ReservationStatus.CONFIRMED, line.getStatus());
        assertEquals(Instant.parse("2026-09-26T13:05:00Z"), line.getConfirmedAt());
        var sku1 = context.inventoryPositionRepository().findBySku("SKU-001").orElseThrow();
        assertEquals(9, sku1.getAvailableQuantity());
        assertEquals(0, sku1.getReservedQuantity());
        assertEquals(1, sku1.getSoldQuantity());
        assertTrue(producer.getOnStockReservationConfirmedCapturedMessages().isEmpty());
    }

    @Test
    void confirmStockReservationUnknownOrderNotHeldTest() {
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();

        var result =
                inventoryService.confirmStockReservation(new ConfirmStockReservationInput().setOrderId("ORD-NONE"));

        assertEquals(ConfirmStockReservationOutcome.NOT_HELD, result.getOutcome());
        assertNull(result.getConfirmed());
        assertEquals("ORD-NONE", result.getNotHeld().getOrderId());
        assertTrue(producer.getOnStockReservationConfirmedCapturedMessages().isEmpty());
    }
}
