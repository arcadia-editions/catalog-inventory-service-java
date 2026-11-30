package com.arcadiaeditions.catalog.inventory.core.application;

import com.arcadiaeditions.catalog.inventory.asyncapi.provider.*;
import com.arcadiaeditions.catalog.inventory.core.application.mappers.*;
import com.arcadiaeditions.catalog.inventory.core.domain.*;
import com.arcadiaeditions.catalog.inventory.core.inbound.*;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.*;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.*;
import com.arcadiaeditions.catalog.inventory.core.outbound.payments.*;
// import com.arcadiaeditions.catalog.inventory.events.avro.*;
import java.math.*;
import java.time.*;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service Implementation for managing [StockReservation].
 */
@Service
@Transactional
@org.jspecify.annotations.NullMarked
public class InventoryServiceImpl implements InventoryService {

    private static final Duration RESERVATION_TTL = Duration.ofMinutes(10);

    private final Logger log = LoggerFactory.getLogger(getClass());

    private final InventoryServiceMapper inventoryServiceMapper = InventoryServiceMapper.INSTANCE;

    private final StockReservationRepository stockReservationRepository;

    private final InventoryPositionRepository inventoryPositionRepository;

    private final PaymentsProcessingClient paymentsProcessingClient;

    private final EventsMapper eventsMapper = EventsMapper.INSTANCE;
    private final InventoryEventsProducer eventsProducer;

    /** reservedAt, expiresAt, confirmedAt, releasedAt. */
    private final Clock clock;

    /**
     * Constructor.
     */
    public InventoryServiceImpl(
            StockReservationRepository stockReservationRepository,
            InventoryPositionRepository inventoryPositionRepository,
            InventoryEventsProducer eventsProducer,
            PaymentsProcessingClient paymentsProcessingClient,
            Clock clock) {
        this.stockReservationRepository = stockReservationRepository;
        this.inventoryPositionRepository = inventoryPositionRepository;
        this.eventsProducer = eventsProducer;
        this.paymentsProcessingClient = paymentsProcessingClient;
        this.clock = clock;
    }

    public ReserveStockResult reserveStock(ReserveStockInput input) {

        log.debug("Request reserveStock: {}", input);

        if (!stockReservationRepository.findByOrderId(input.getOrderId()).isEmpty()) {
            throw new IllegalStateException("Order " + input.getOrderId() + " already has reservations");
        }

        // availability is checked against the sum of the lines of each sku (ADR 0002)
        Map<String, Integer> requested = new LinkedHashMap<>();
        input.getItems().forEach(item -> requested.merge(item.getSku(), item.getQuantity(), Integer::sum));
        Map<String, InventoryPosition> positions = new HashMap<>();
        List<StockUnavailableLine> shortLines = new ArrayList<>();
        requested.forEach((sku, quantity) -> {
            var position = inventoryPositionRepository.findBySku(sku).orElse(null);
            int available = position == null ? 0 : position.getAvailableQuantity();
            if (available < quantity) {
                shortLines.add(new StockUnavailableLine()
                        .setSku(sku)
                        .setRequestedQuantity(quantity)
                        .setAvailableQuantity(available));
            } else {
                positions.put(sku, position);
            }
        });
        if (!shortLines.isEmpty()) {
            // no reservation, no counter change
            return new ReserveStockResult()
                    .setOutcome(ReserveStockOutcome.UNAVAILABLE)
                    .setUnavailable(new StockUnavailableResult()
                            .setOrderId(input.getOrderId())
                            .setUnavailableItems(shortLines));
        }

        var reservedAt = clock.instant();
        var expiresAt = reservedAt.plus(RESERVATION_TTL);
        var reservations = input.getItems().stream()
                .map(item -> new StockReservation()
                        .setReservationId(UuidV7.next(reservedAt).toString())
                        .setOrderId(input.getOrderId())
                        .setSku(item.getSku())
                        .setQuantity(item.getQuantity())
                        .setStatus(ReservationStatus.RESERVED)
                        .setReservedAt(reservedAt)
                        .setExpiresAt(expiresAt))
                .toList();
        requested.forEach((sku, quantity) -> {
            var position = positions.get(sku);
            position.setAvailableQuantity(position.getAvailableQuantity() - quantity);
            position.setReservedQuantity(position.getReservedQuantity() + quantity);
        });
        inventoryPositionRepository.saveAll(positions.values());
        var saved = stockReservationRepository.saveAll(reservations);

        var lines = saved.stream()
                .map(r -> new StockReservedLine()
                        .setReservationId(r.getReservationId())
                        .setSku(r.getSku())
                        .setQuantity(r.getQuantity())
                        .setReservedAt(r.getReservedAt()))
                .toList();
        return new ReserveStockResult()
                .setOutcome(ReserveStockOutcome.RESERVED)
                .setReserved(new StockReservedResult()
                        .setOrderId(input.getOrderId())
                        .setExpiresAt(expiresAt)
                        .setReservations(lines));
    }

    public List<StockReservation> releaseStock(ReleaseStockInput input) {

        log.debug("Request releaseStock: {}", input);

        var reservations = stockReservationRepository.findByOrderId(input.getOrderId());
        if (reservations.isEmpty()
                || reservations.stream().allMatch(r -> r.getStatus() == ReservationStatus.RELEASED)) {
            // ADR 0002: an orderId with no reservations, or already RELEASED (redelivery): no change, no event
            return reservations;
        }
        reservations.forEach(StockReservationTransitions::ensureCanReleaseStock);

        var releasedAt = clock.instant();
        var positions = new ArrayList<InventoryPosition>();
        // counters per sku (ADR 0002): from RESERVED available+q reserved-q; from CONFIRMED available+q sold-q
        Map<String, InventoryPosition> bySku = new HashMap<>();
        reservations.forEach(r -> {
            var position = bySku.computeIfAbsent(
                    r.getSku(),
                    sku -> inventoryPositionRepository.findBySku(sku).orElseThrow());
            position.setAvailableQuantity(position.getAvailableQuantity() + r.getQuantity());
            if (r.getStatus() == ReservationStatus.RESERVED) {
                position.setReservedQuantity(position.getReservedQuantity() - r.getQuantity());
            } else {
                position.setSoldQuantity(position.getSoldQuantity() - r.getQuantity());
            }
            r.setStatus(ReservationStatus.RELEASED);
            r.setReleasedAt(releasedAt);
            r.setReleaseReason(input.getReason());
        });
        positions.addAll(bySku.values());
        inventoryPositionRepository.saveAll(positions);
        var saved = stockReservationRepository.saveAll(reservations);

        eventsProducer.onStockReleased(
                eventsMapper.asStockReleased(input.getOrderId(), input.getReason(), releasedAt, saved),
                new InventoryEventsProducer.StockReleasedHeaders());
        return saved;
    }

    public List<StockReservation> expireReservation(ExpireReservationInput input) {

        log.debug("Request expireReservation: {}", input);

        var reserved = stockReservationRepository.findByOrderId(input.getOrderId()).stream()
                .filter(r -> r.getStatus() == ReservationStatus.RESERVED)
                .toList();
        if (reserved.isEmpty()) {
            // late fire: no RESERVED line, no payments call, no change, no event
            return reserved;
        }
        if (!(paymentsProcessingClient.getPaymentStatus(input.getOrderId())
                instanceof PaymentStatusResult.NoPaymentResult)) {
            // PaymentStartedResult: payment owns the end, nothing happens
            return reserved;
        }
        reserved.forEach(StockReservationTransitions::ensureCanExpireReservation);

        var releasedAt = clock.instant();
        // counters per sku (ADR 0002): from RESERVED available+q reserved-q
        Map<String, InventoryPosition> bySku = new HashMap<>();
        reserved.forEach(r -> {
            var position = bySku.computeIfAbsent(
                    r.getSku(),
                    sku -> inventoryPositionRepository.findBySku(sku).orElseThrow());
            position.setAvailableQuantity(position.getAvailableQuantity() + r.getQuantity());
            position.setReservedQuantity(position.getReservedQuantity() - r.getQuantity());
            r.setStatus(ReservationStatus.RELEASED);
            r.setReleasedAt(releasedAt);
            r.setReleaseReason(StockReleaseReason.RESERVATION_EXPIRED);
        });
        inventoryPositionRepository.saveAll(bySku.values());
        var saved = stockReservationRepository.saveAll(reserved);

        eventsProducer.onStockReleased(
                eventsMapper.asStockReleased(
                        input.getOrderId(), StockReleaseReason.RESERVATION_EXPIRED, releasedAt, saved),
                new InventoryEventsProducer.StockReleasedHeaders());
        return saved;
    }

    public ConfirmStockReservationResult confirmStockReservation(ConfirmStockReservationInput input) {

        log.debug("Request confirmStockReservation: {}", input);

        var reservations = stockReservationRepository.findByOrderId(input.getOrderId());
        if (reservations.isEmpty()) {
            // ADR 0002: an orderId with no reservations is not held
            return notHeld(input.getOrderId());
        }
        if (reservations.stream().allMatch(r -> r.getStatus() == ReservationStatus.CONFIRMED)) {
            // redelivery: no change, no event
            return confirmed(input.getOrderId(), reservations.get(0).getConfirmedAt());
        }
        if (reservations.stream().anyMatch(r -> r.getStatus() != ReservationStatus.RESERVED)) {
            // released (timer, payment) or mixed order: not held, no change, no event
            return notHeld(input.getOrderId());
        }
        reservations.forEach(StockReservationTransitions::ensureCanConfirmStockReservation);

        var confirmedAt = clock.instant();
        reservations.forEach(r -> {
            r.setStatus(ReservationStatus.CONFIRMED);
            r.setConfirmedAt(confirmedAt);
        });
        Map<String, Integer> quantities = new LinkedHashMap<>();
        reservations.forEach(r -> quantities.merge(r.getSku(), r.getQuantity(), Integer::sum));
        var positions = new ArrayList<InventoryPosition>();
        quantities.forEach((sku, quantity) -> {
            var position = inventoryPositionRepository.findBySku(sku).orElseThrow();
            position.setReservedQuantity(position.getReservedQuantity() - quantity);
            position.setSoldQuantity(position.getSoldQuantity() + quantity);
            positions.add(position);
        });
        inventoryPositionRepository.saveAll(positions);
        var saved = stockReservationRepository.saveAll(reservations);

        eventsProducer.onStockReservationConfirmed(
                eventsMapper.asStockReservationConfirmed(input.getOrderId(), confirmedAt, saved),
                new InventoryEventsProducer.StockReservationConfirmedHeaders());
        return confirmed(input.getOrderId(), confirmedAt);
    }

    private ConfirmStockReservationResult confirmed(String orderId, Instant confirmedAt) {
        return new ConfirmStockReservationResult()
                .setOutcome(ConfirmStockReservationOutcome.CONFIRMED)
                .setConfirmed(new StockReservationConfirmedResult()
                        .setOrderId(orderId)
                        .setConfirmedAt(confirmedAt));
    }

    private ConfirmStockReservationResult notHeld(String orderId) {
        return new ConfirmStockReservationResult()
                .setOutcome(ConfirmStockReservationOutcome.NOT_HELD)
                .setNotHeld(new StockReservationNotHeldResult().setOrderId(orderId));
    }
}
