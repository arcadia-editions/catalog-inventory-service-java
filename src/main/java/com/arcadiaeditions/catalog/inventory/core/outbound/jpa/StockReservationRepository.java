package com.arcadiaeditions.catalog.inventory.core.outbound.jpa;

import com.arcadiaeditions.catalog.inventory.core.domain.*;
import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the StockReservation entity.
 */
@SuppressWarnings("unused")
@Repository
public interface StockReservationRepository extends JpaRepository<StockReservation, Long> {

    List<StockReservation> findByOrderId(String orderId);

    /** ReservationExpired timer: orderIds with a line in {@code status} whose expiresAt is at or before {@code now}, sorted. */
    @Query("select distinct r.orderId from StockReservation r where r.status = :status and r.expiresAt <= :now"
            + " order by r.orderId")
    List<String> findDistinctOrderIdsByStatusAndExpiresAtLessThanEqual(
            @org.springframework.data.repository.query.Param("status") ReservationStatus status,
            @org.springframework.data.repository.query.Param("now") Instant now);
}
