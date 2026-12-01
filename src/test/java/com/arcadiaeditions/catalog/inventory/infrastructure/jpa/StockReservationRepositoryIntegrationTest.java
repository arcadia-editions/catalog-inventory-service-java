package com.arcadiaeditions.catalog.inventory.infrastructure.jpa;

import com.arcadiaeditions.catalog.inventory.core.domain.*;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.StockReservationRepository;
import jakarta.persistence.EntityManager;
import java.time.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class StockReservationRepositoryIntegrationTest extends BaseRepositoryIntegrationTest {

    @Autowired
    EntityManager entityManager;

    @Autowired
    StockReservationRepository stockReservationRepository;

    @Test
    void findAllTest() {
        var results = stockReservationRepository.findAll();
        Assertions.assertFalse(results.isEmpty());
    }

    @Test
    void findByIdTest() {
        var id = 1L;
        var stockReservation = stockReservationRepository.findById(id).orElseThrow();
        Assertions.assertNotNull(stockReservation.getId());
        Assertions.assertNotNull(stockReservation.getVersion());
    }

    @Test
    void findByOrderIdTest() {
        // data.sql C-02: ORD-002, one RESERVED reservation per line (SKU-002 x2, SKU-003 x1).
        // ids = 1 + (k-1)*50: row 2 is 51 (RSV-002-1), row 3 is 101 (RSV-002-2).
        var reservedAt = Instant.parse("2026-10-14T09:50:02Z");
        var expiresAt = Instant.parse("2026-10-14T10:00:02Z");
        var byReservationId = stockReservationRepository.findByOrderId("ORD-002").stream()
                .collect(Collectors.toMap(StockReservation::getReservationId, reservation -> reservation));
        Assertions.assertEquals(2, byReservationId.size());

        var line1 = byReservationId.get("RSV-002-1");
        Assertions.assertNotNull(line1);
        Assertions.assertEquals(51L, line1.getId());
        Assertions.assertEquals("ORD-002", line1.getOrderId());
        Assertions.assertEquals("SKU-002", line1.getSku());
        Assertions.assertEquals(2, line1.getQuantity());
        Assertions.assertEquals(ReservationStatus.RESERVED, line1.getStatus());
        Assertions.assertEquals(reservedAt, line1.getReservedAt());
        Assertions.assertEquals(expiresAt, line1.getExpiresAt());
        Assertions.assertNull(line1.getConfirmedAt());
        Assertions.assertNull(line1.getReleasedAt());
        Assertions.assertNull(line1.getReleaseReason());

        var line2 = byReservationId.get("RSV-002-2");
        Assertions.assertNotNull(line2);
        Assertions.assertEquals(101L, line2.getId());
        Assertions.assertEquals("ORD-002", line2.getOrderId());
        Assertions.assertEquals("SKU-003", line2.getSku());
        Assertions.assertEquals(1, line2.getQuantity());
        Assertions.assertEquals(ReservationStatus.RESERVED, line2.getStatus());
        Assertions.assertEquals(reservedAt, line2.getReservedAt());
        Assertions.assertEquals(expiresAt, line2.getExpiresAt());
        Assertions.assertNull(line2.getConfirmedAt());
        Assertions.assertNull(line2.getReleasedAt());
        Assertions.assertNull(line2.getReleaseReason());

        Assertions.assertTrue(
                stockReservationRepository.findByOrderId("ORD-UNKNOWN").isEmpty());
    }

    @Test
    void findDistinctOrderIdsByStatusAndExpiresAtLessThanEqualTest() {
        // data.sql: C-11 (ORD-011) expired 09:55:11, C-02 (ORD-002, 2 lines) expires 10:00:02; others not RESERVED
        var now = Instant.parse("2026-10-14T10:00:00Z");
        Assertions.assertEquals(
                java.util.List.of("ORD-011"),
                stockReservationRepository.findDistinctOrderIdsByStatusAndExpiresAtLessThanEqual(
                        ReservationStatus.RESERVED, now));
        Assertions.assertEquals(
                java.util.List.of("ORD-002", "ORD-011"),
                stockReservationRepository.findDistinctOrderIdsByStatusAndExpiresAtLessThanEqual(
                        ReservationStatus.RESERVED, Instant.parse("2026-10-14T10:00:02Z")));
    }

    @Test
    void saveTest() {
        StockReservation stockReservation = new StockReservation();
        stockReservation.setReservationId("");
        stockReservation.setOrderId("");
        stockReservation.setSku("");
        stockReservation.setQuantity(0);
        stockReservation.setStatus(ReservationStatus.values()[0]);
        stockReservation.setReservedAt(Instant.now());
        stockReservation.setExpiresAt(Instant.now());
        stockReservation.setConfirmedAt(Instant.now());
        stockReservation.setReleasedAt(Instant.now());
        stockReservation.setReleaseReason(StockReleaseReason.values()[0]);

        // Persist aggregate root
        var created = stockReservationRepository.save(stockReservation);

        // reloading to get relationships persisted by id
        entityManager.flush();
        entityManager.refresh(created);
        Assertions.assertNotNull(created.getId());
        Assertions.assertNotNull(created.getVersion());
    }

    @Test
    void updateTest() {
        var id = 1L;
        // Fixed test now from data.sql. A whole second survives PostgreSQL microsecond truncation.
        var at = Instant.parse("2026-10-14T10:00:00Z");
        var stockReservation = stockReservationRepository.findById(id).orElseThrow();
        stockReservation.setReservationId("");
        stockReservation.setOrderId("");
        stockReservation.setSku("");
        stockReservation.setQuantity(0);
        stockReservation.setStatus(ReservationStatus.values()[0]);
        stockReservation.setReservedAt(at);
        stockReservation.setExpiresAt(at);
        stockReservation.setConfirmedAt(at);
        stockReservation.setReleasedAt(at);
        stockReservation.setReleaseReason(StockReleaseReason.values()[0]);

        stockReservation = stockReservationRepository.save(stockReservation);
        Assertions.assertEquals("", stockReservation.getReservationId());
        Assertions.assertEquals("", stockReservation.getOrderId());
        Assertions.assertEquals("", stockReservation.getSku());
        Assertions.assertEquals(0, stockReservation.getQuantity());
        Assertions.assertEquals(ReservationStatus.values()[0], stockReservation.getStatus());
        Assertions.assertEquals(at, stockReservation.getReservedAt());
        Assertions.assertEquals(at, stockReservation.getExpiresAt());
        Assertions.assertEquals(at, stockReservation.getConfirmedAt());
        Assertions.assertEquals(at, stockReservation.getReleasedAt());
        Assertions.assertEquals(StockReleaseReason.values()[0], stockReservation.getReleaseReason());
    }

    @Test
    void deleteTest() {
        var id = 1L;
        stockReservationRepository.deleteById(id);
        var notFound = stockReservationRepository.findById(id);
        Assertions.assertFalse(notFound.isPresent());
    }
}
