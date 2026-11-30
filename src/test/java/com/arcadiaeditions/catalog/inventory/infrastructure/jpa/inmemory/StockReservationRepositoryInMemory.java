package com.arcadiaeditions.catalog.inventory.infrastructure.jpa.inmemory;

import com.arcadiaeditions.catalog.inventory.core.domain.*;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.StockReservationRepository;
import java.math.*;
import java.time.*;
import java.util.*;

public class StockReservationRepositoryInMemory extends InMemoryJpaRepository<StockReservation>
        implements StockReservationRepository {

    @Override
    public List<StockReservation> findByOrderId(String orderId) {
        return findByField("orderId", orderId);
    }

    @Override
    public List<String> findDistinctOrderIdsByStatusAndExpiresAtLessThanEqual(ReservationStatus status, Instant now) {
        return findAll().stream()
                .filter(r -> r.getStatus() == status)
                .filter(r -> r.getExpiresAt() != null && !r.getExpiresAt().isAfter(now))
                .map(StockReservation::getOrderId)
                .distinct()
                .sorted()
                .toList();
    }
}
