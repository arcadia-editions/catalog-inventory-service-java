package com.arcadiaeditions.catalog.inventory.core.application;

import static org.junit.jupiter.api.Assertions.*;

import com.arcadiaeditions.catalog.inventory.config.*;
import com.arcadiaeditions.catalog.inventory.core.domain.*;
import com.arcadiaeditions.catalog.inventory.infrastructure.jpa.inmemory.*;
import com.arcadiaeditions.catalog.inventory.infrastructure.payments.inmemory.PaymentsProcessingClientStub;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ReservationExpired timer (ZFL @time("10 minutes after OrderCreated"), ZDL @timer reservation-expired-event-v1):
 * expireReservation once per order whose RESERVED lines are past expiresAt by the fixed test Clock.
 */
class ReservationExpiredSchedulerTest {

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();
    InventoryServiceImpl inventoryService = context.inventoryService();
    StockReservationRepositoryInMemory stockReservationRepository = context.stockReservationRepository();
    PaymentsProcessingClientStub payments = context.paymentsProcessingClient();

    ReservationExpiredScheduler scheduler =
            new ReservationExpiredScheduler(stockReservationRepository, inventoryService, TestClock.FIXED);

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    private Map<String, String> snapshotExcept(String orderId) {
        return stockReservationRepository.findAll().stream()
                .filter(r -> !orderId.equals(r.getOrderId()))
                .collect(Collectors.toMap(
                        StockReservation::getReservationId,
                        r -> r.getStatus() + "|" + r.getReleasedAt() + "|" + r.getReleaseReason()));
    }

    @Test
    void oneTickExpiresC11OnlyAndSecondTickDoesNothing() {
        var producer = context.getEventsProducerInMemoryContext().inventoryEventsProducer();
        var others = snapshotExcept("ORD-011");

        var fired = scheduler.expireDueReservations();

        // C-11 past deadline (09:55:11), stub default NO_PAYMENT: released as RESERVATION_EXPIRED
        assertEquals(List.of("ORD-011"), fired);
        assertEquals(List.of("ORD-011"), payments.getRequestedOrderIds());
        var line = stockReservationRepository.findByOrderId("ORD-011").get(0);
        assertEquals(ReservationStatus.RELEASED, line.getStatus());
        assertEquals(StockReleaseReason.RESERVATION_EXPIRED, line.getReleaseReason());
        assertEquals(TestClock.NOW, line.getReleasedAt());
        assertEquals(1, producer.getOnStockReleasedCapturedMessages().size());

        // C-02 (expires 10:00:02, before deadline) and every non-RESERVED order untouched
        assertEquals(others, snapshotExcept("ORD-011"));
        stockReservationRepository
                .findByOrderId("ORD-002")
                .forEach(r -> assertEquals(ReservationStatus.RESERVED, r.getStatus()));

        // second tick: nothing more
        assertEquals(List.of(), scheduler.expireDueReservations());
        assertEquals(List.of("ORD-011"), payments.getRequestedOrderIds());
        assertEquals(1, producer.getOnStockReleasedCapturedMessages().size());
    }

    @Test
    void oneFailingOrderDoesNotStopTheOthers() {
        // inline: an expired RESERVED line whose sku has no inventory position, so expireReservation throws
        var broken = new StockReservation()
                .setReservationId("RSV-000-1")
                .setOrderId("ORD-000")
                .setSku("SKU-099")
                .setQuantity(1)
                .setStatus(ReservationStatus.RESERVED)
                .setReservedAt(TestClock.NOW.minus(Duration.ofMinutes(20)))
                .setExpiresAt(TestClock.NOW.minus(Duration.ofMinutes(10)));
        stockReservationRepository.save(broken);

        var fired = scheduler.expireDueReservations();

        assertEquals(List.of("ORD-000", "ORD-011"), fired);
        assertEquals(
                ReservationStatus.RELEASED,
                stockReservationRepository.findByOrderId("ORD-011").get(0).getStatus());
        assertEquals(
                ReservationStatus.RESERVED,
                stockReservationRepository.findByOrderId("ORD-000").get(0).getStatus());
    }
}
