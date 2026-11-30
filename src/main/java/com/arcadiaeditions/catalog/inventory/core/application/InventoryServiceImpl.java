package com.arcadiaeditions.catalog.inventory.core.application;

import com.arcadiaeditions.catalog.inventory.asyncapi.provider.*;
import com.arcadiaeditions.catalog.inventory.core.application.mappers.*;
import com.arcadiaeditions.catalog.inventory.core.domain.*;
import com.arcadiaeditions.catalog.inventory.core.inbound.*;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.*;
import com.arcadiaeditions.catalog.inventory.core.outbound.jpa.*;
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
            Clock clock) {
        this.stockReservationRepository = stockReservationRepository;
        this.inventoryPositionRepository = inventoryPositionRepository;
        this.eventsProducer = eventsProducer;
        this.clock = clock;
    }

    Clock clock() {
        return clock;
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
        requested.forEach((sku, quantity) -> {
            var position = inventoryPositionRepository.findBySku(sku).orElse(null);
            if (position == null || position.getAvailableQuantity() < quantity) {
                // TODO T-12: answer UNAVAILABLE with the short lines
                throw new IllegalStateException("Not enough stock of " + sku + " for order " + input.getOrderId());
            }
            positions.put(sku, position);
        });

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

        // TODO CUSTOM_REQUIRED: load the StockReservation(s) this transition applies to, e.g. by a correlation key in
        // the input
        List<StockReservation> stockReservations = List.of();
        stockReservations.forEach(existingStockReservation -> {
            StockReservationTransitions.ensureCanReleaseStock(existingStockReservation);
            inventoryServiceMapper.update(existingStockReservation, input);
            existingStockReservation.setStatus(ReservationStatus.RELEASED);
        });
        stockReservations = stockReservationRepository.saveAll(stockReservations);
        // emit events
        stockReservations.forEach(eventSource -> {
            var stockReleased = eventsMapper.asStockReleased(eventSource);
            eventsProducer.onStockReleased(stockReleased);
        });
        return stockReservations;
    }

    public List<StockReservation> expireReservation(ExpireReservationInput input) {
        // TODO: call PaymentsProcessingZdl PaymentsProcessingService.getPaymentStatus(GetPaymentStatusInput) ->
        // GetPaymentStatusResult

        log.debug("Request expireReservation: {}", input);

        // TODO CUSTOM_REQUIRED: load the StockReservation(s) this transition applies to, e.g. by a correlation key in
        // the input
        List<StockReservation> stockReservations = List.of();
        stockReservations.forEach(existingStockReservation -> {
            StockReservationTransitions.ensureCanExpireReservation(existingStockReservation);
            inventoryServiceMapper.update(existingStockReservation, input);
            existingStockReservation.setStatus(ReservationStatus.RELEASED);
        });
        stockReservations = stockReservationRepository.saveAll(stockReservations);
        // emit events
        stockReservations.forEach(eventSource -> {
            var stockReleased = eventsMapper.asStockReleased(eventSource);
            eventsProducer.onStockReleased(stockReleased);
        });
        return stockReservations;
    }

    public ConfirmStockReservationResult confirmStockReservation(ConfirmStockReservationInput input) {

        log.debug("Request confirmStockReservation: {}", input);

        // TODO CUSTOM_REQUIRED: load the StockReservation this transition applies to, e.g. by a correlation key in the
        // input
        Optional<StockReservation> foundStockReservation = Optional.empty();
        var stockReservation = foundStockReservation
                .map(existingStockReservation -> {
                    StockReservationTransitions.ensureCanConfirmStockReservation(existingStockReservation);
                    inventoryServiceMapper.update(existingStockReservation, input);
                    existingStockReservation.setStatus(ReservationStatus.CONFIRMED);
                    return existingStockReservation;
                })
                .map(stockReservationRepository::save)
                .orElseThrow();
        // emit events
        var stockReservationConfirmed = eventsMapper.asStockReservationConfirmed(input);
        eventsProducer.onStockReservationConfirmed(stockReservationConfirmed);
        return inventoryServiceMapper.asConfirmStockReservationResult(stockReservation);
    }
}
