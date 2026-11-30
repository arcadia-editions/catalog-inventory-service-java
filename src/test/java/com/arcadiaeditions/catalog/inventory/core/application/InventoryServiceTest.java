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
    void releaseStockTest() {
        var positions = context.inventoryPositionRepository();
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();

        var result = inventoryService.releaseStock(
                new ReleaseStockInput().setOrderId("ORD-002").setReason(StockReleaseReason.PAYMENT_DECLINED));

        var now = TestClock.NOW;
        assertEquals(2, result.size());
        var saved = stockReservationRepository.findByOrderId("ORD-002");
        assertEquals(2, saved.size());
        saved.forEach(r -> {
            assertEquals(ReservationStatus.RELEASED, r.getStatus());
            assertEquals(now, r.getReleasedAt());
            assertEquals(StockReleaseReason.PAYMENT_DECLINED, r.getReleaseReason());
        });
        var sku2 = positions.findBySku("SKU-002").orElseThrow();
        assertEquals(97 + 2, sku2.getAvailableQuantity());
        assertEquals(3 - 2, sku2.getReservedQuantity());
        assertEquals(0, sku2.getSoldQuantity());
        var sku3 = positions.findBySku("SKU-003").orElseThrow();
        assertEquals(8 + 1, sku3.getAvailableQuantity());
        assertEquals(1 - 1, sku3.getReservedQuantity());
        assertEquals(1, sku3.getSoldQuantity());

        var events = producer.getOnStockReleasedCapturedMessages();
        assertEquals(1, events.size());
        var event = (com.arcadiaeditions.catalog.inventory.events.avro.StockReleased)
                events.get(0).getPayload();
        assertEquals("ORD-002", event.getOrderId().toString());
        assertEquals(
                com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.PAYMENT_DECLINED,
                event.getReason());
        assertEquals(now.toString(), event.getReleasedAt().toString());
        assertEquals(2, event.getItems().size());
        assertEquals(
                java.util.Set.of("SKU-002", "SKU-003"),
                event.getItems().stream().map(i -> i.getSku().toString()).collect(java.util.stream.Collectors.toSet()));
        assertEquals(
                java.util.Set.of("RSV-002-1", "RSV-002-2"),
                event.getItems().stream()
                        .map(i -> i.getReservationId().toString())
                        .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void releaseStockFromConfirmedTest() {
        var positions = context.inventoryPositionRepository();
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();

        inventoryService.releaseStock(
                new ReleaseStockInput().setOrderId("ORD-012").setReason(StockReleaseReason.PAYMENT_VOID_FAILED));

        var line = stockReservationRepository.findByOrderId("ORD-012").get(0);
        assertEquals(ReservationStatus.RELEASED, line.getStatus());
        assertEquals(TestClock.NOW, line.getReleasedAt());
        assertEquals(StockReleaseReason.PAYMENT_VOID_FAILED, line.getReleaseReason());
        var sku3 = positions.findBySku("SKU-003").orElseThrow();
        assertEquals(8 + 1, sku3.getAvailableQuantity());
        assertEquals(1, sku3.getReservedQuantity());
        assertEquals(1 - 1, sku3.getSoldQuantity());
        var events = producer.getOnStockReleasedCapturedMessages();
        assertEquals(1, events.size());
        var event = (com.arcadiaeditions.catalog.inventory.events.avro.StockReleased)
                events.get(0).getPayload();
        assertEquals("ORD-012", event.getOrderId().toString());
        assertEquals(1, event.getItems().size());
    }

    @Test
    void releaseStockRedeliveryTest() {
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();

        var result = inventoryService.releaseStock(
                new ReleaseStockInput().setOrderId("ORD-003").setReason(StockReleaseReason.PAYMENT_VOIDED));

        assertEquals(1, result.size());
        var line = stockReservationRepository.findByOrderId("ORD-003").get(0);
        assertEquals(ReservationStatus.RELEASED, line.getStatus());
        assertEquals(Instant.parse("2026-10-14T09:51:03Z"), line.getReleasedAt());
        assertEquals(StockReleaseReason.PAYMENT_DECLINED, line.getReleaseReason());
        var sku2 = context.inventoryPositionRepository().findBySku("SKU-002").orElseThrow();
        assertEquals(97, sku2.getAvailableQuantity());
        assertEquals(3, sku2.getReservedQuantity());
        assertTrue(producer.getOnStockReleasedCapturedMessages().isEmpty());
    }

    @Test
    void releaseStockUnknownOrderTest() {
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();

        var result = inventoryService.releaseStock(
                new ReleaseStockInput().setOrderId("ORD-NONE").setReason(StockReleaseReason.PAYMENT_DECLINED));

        assertTrue(result.isEmpty());
        assertTrue(producer.getOnStockReleasedCapturedMessages().isEmpty());
    }

    @Test
    void expireReservationTest() {
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();
        var payments = context
                .<com.arcadiaeditions.catalog.inventory.infrastructure.payments.inmemory.PaymentsProcessingClientStub>
                        paymentsProcessingClient();

        var result = inventoryService.expireReservation(new ExpireReservationInput().setOrderId("ORD-011"));

        assertEquals(1, result.size());
        var line = stockReservationRepository.findByOrderId("ORD-011").get(0);
        assertEquals(ReservationStatus.RELEASED, line.getStatus());
        assertEquals(StockReleaseReason.RESERVATION_EXPIRED, line.getReleaseReason());
        assertEquals(TestClock.NOW, line.getReleasedAt());
        var sku2 = context.inventoryPositionRepository().findBySku("SKU-002").orElseThrow();
        assertEquals(97 + 1, sku2.getAvailableQuantity());
        assertEquals(3 - 1, sku2.getReservedQuantity());
        assertEquals(0, sku2.getSoldQuantity());
        assertEquals(java.util.List.of("ORD-011"), payments.getRequestedOrderIds());
        var events = producer.getOnStockReleasedCapturedMessages();
        assertEquals(1, events.size());
        var event = (com.arcadiaeditions.catalog.inventory.events.avro.StockReleased)
                events.get(0).getPayload();
        assertEquals("ORD-011", event.getOrderId().toString());
        assertEquals(
                com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason.RESERVATION_EXPIRED,
                event.getReason());
        assertEquals(1, event.getItems().size());
    }

    @Test
    void expireReservationPaymentStartedTest() {
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();
        var payments = context
                .<com.arcadiaeditions.catalog.inventory.infrastructure.payments.inmemory.PaymentsProcessingClientStub>
                        paymentsProcessingClient();
        payments.givenPaymentStarted("ORD-011", "AUTHORIZATION_REQUESTED");

        var result = inventoryService.expireReservation(new ExpireReservationInput().setOrderId("ORD-011"));

        assertEquals(1, result.size());
        assertEquals(ReservationStatus.RESERVED, result.get(0).getStatus());
        var line = stockReservationRepository.findByOrderId("ORD-011").get(0);
        assertEquals(ReservationStatus.RESERVED, line.getStatus());
        assertNull(line.getReleasedAt());
        var sku2 = context.inventoryPositionRepository().findBySku("SKU-002").orElseThrow();
        assertEquals(97, sku2.getAvailableQuantity());
        assertEquals(3, sku2.getReservedQuantity());
        assertEquals(java.util.List.of("ORD-011"), payments.getRequestedOrderIds());
        assertTrue(producer.getOnStockReleasedCapturedMessages().isEmpty());
    }

    @Test
    void expireReservationLateFireTest() {
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();
        var payments = context
                .<com.arcadiaeditions.catalog.inventory.infrastructure.payments.inmemory.PaymentsProcessingClientStub>
                        paymentsProcessingClient();

        // C-03 (RELEASED), C-06 (RELEASED RESERVATION_EXPIRED), C-01 (CONFIRMED), unknown order
        for (var orderId : java.util.List.of("ORD-003", "ORD-006", "ORD-001", "ORD-NONE")) {
            var before = stockReservationRepository.findByOrderId(orderId);
            var result = inventoryService.expireReservation(new ExpireReservationInput().setOrderId(orderId));
            assertTrue(result.isEmpty());
            assertEquals(
                    before.stream().map(StockReservation::getStatus).toList(),
                    stockReservationRepository.findByOrderId(orderId).stream()
                            .map(StockReservation::getStatus)
                            .toList());
        }
        assertTrue(payments.getRequestedOrderIds().isEmpty());
        assertTrue(producer.getOnStockReleasedCapturedMessages().isEmpty());
        var sku2 = context.inventoryPositionRepository().findBySku("SKU-002").orElseThrow();
        assertEquals(97, sku2.getAvailableQuantity());
        assertEquals(3, sku2.getReservedQuantity());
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

    @Test
    void confirmStockReservationNotHeldTest() {
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();

        var result = inventoryService.confirmStockReservation(new ConfirmStockReservationInput().setOrderId("ORD-005"));

        assertEquals(ConfirmStockReservationOutcome.NOT_HELD, result.getOutcome());
        assertNull(result.getConfirmed());
        assertEquals("ORD-005", result.getNotHeld().getOrderId());
        var line = stockReservationRepository.findByOrderId("ORD-005").get(0);
        assertEquals(ReservationStatus.RELEASED, line.getStatus());
        assertNull(line.getConfirmedAt());
        var sku2 = context.inventoryPositionRepository().findBySku("SKU-002").orElseThrow();
        assertEquals(97, sku2.getAvailableQuantity());
        assertEquals(3, sku2.getReservedQuantity());
        assertEquals(0, sku2.getSoldQuantity());
        assertTrue(producer.getOnStockReservationConfirmedCapturedMessages().isEmpty());
    }

    @Test
    void confirmStockReservationMixedOrderNotHeldTest() {
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();
        var lines = stockReservationRepository.findByOrderId("ORD-002");
        lines.get(0).setStatus(ReservationStatus.RELEASED);
        stockReservationRepository.save(lines.get(0));

        var result = inventoryService.confirmStockReservation(new ConfirmStockReservationInput().setOrderId("ORD-002"));

        assertEquals(ConfirmStockReservationOutcome.NOT_HELD, result.getOutcome());
        assertEquals("ORD-002", result.getNotHeld().getOrderId());
        var after = stockReservationRepository.findByOrderId("ORD-002");
        assertTrue(after.stream().noneMatch(r -> r.getStatus() == ReservationStatus.CONFIRMED));
        assertTrue(producer.getOnStockReservationConfirmedCapturedMessages().isEmpty());
    }
}
