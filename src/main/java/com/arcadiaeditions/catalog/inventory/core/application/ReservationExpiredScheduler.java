package com.arcadiaeditions.catalog.inventory.core.application;

import com.arcadiaeditions.catalog.inventory.core.domain.ReservationStatus;
import com.arcadiaeditions.catalog.inventory.core.inbound.InventoryService;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.ExpireReservationInput;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.StockReservationRepository;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * ReservationExpired timer (ZDL {@code @timer(api: SchedulerApi, channel: "reservation-expired-event-v1")}): runs
 * expireReservation once per order whose RESERVED lines have reached their expiresAt, read from the injected Clock.
 * Not transactional: each expireReservation runs in its own transaction (InventoryServiceImpl), so one failing order
 * is logged, retried on the next run, and does not stop the others.
 *
 * <p>Properties: {@code arcadia.timers.reservation-expired-event-v1.enabled} (default true, false in the test profile)
 * and {@code .fixed-delay} (default PT30S).
 */
@Component
public class ReservationExpiredScheduler {

    public static final String CHANNEL = "reservation-expired-event-v1";

    private final Logger log = LoggerFactory.getLogger(getClass());

    private final StockReservationRepository stockReservationRepository;
    private final InventoryService inventoryService;
    private final Clock clock;

    @Value("${arcadia.timers." + CHANNEL + ".enabled:true}")
    private boolean enabled = true;

    public ReservationExpiredScheduler(
            StockReservationRepository stockReservationRepository, InventoryService inventoryService, Clock clock) {
        this.stockReservationRepository = stockReservationRepository;
        this.inventoryService = inventoryService;
        this.clock = clock;
    }

    @Scheduled(
            fixedDelayString = "${arcadia.timers." + CHANNEL + ".fixed-delay:PT30S}",
            initialDelayString = "${arcadia.timers." + CHANNEL + ".fixed-delay:PT30S}")
    void onTimer() {
        if (enabled) {
            expireDueReservations();
        }
    }

    /**
     * Fires ReservationExpired for every order with a RESERVED line past its deadline.
     *
     * @return the orderIds expireReservation ran for, sorted
     */
    public List<String> expireDueReservations() {
        var orderIds = stockReservationRepository.findDistinctOrderIdsByStatusAndExpiresAtLessThanEqual(
                ReservationStatus.RESERVED, clock.instant());
        orderIds.forEach(orderId -> {
            log.debug("{}: expireReservation {}", CHANNEL, orderId);
            try {
                inventoryService.expireReservation(new ExpireReservationInput().setOrderId(orderId));
            } catch (RuntimeException e) {
                log.error("{}: expireReservation {} failed, retried next run", CHANNEL, orderId, e);
            }
        });
        return orderIds;
    }
}
