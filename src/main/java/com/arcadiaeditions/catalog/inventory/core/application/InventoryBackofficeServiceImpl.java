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
 * Service Implementation for managing [InventoryPosition].
 */
@Service
@Transactional
@org.jspecify.annotations.NullMarked
public class InventoryBackofficeServiceImpl implements InventoryBackofficeService {

    private final Logger log = LoggerFactory.getLogger(getClass());

    private final InventoryBackofficeServiceMapper inventoryBackofficeServiceMapper =
            InventoryBackofficeServiceMapper.INSTANCE;

    private final InventoryPositionRepository inventoryPositionRepository;

    private final EventsMapper eventsMapper = EventsMapper.INSTANCE;
    private final InventoryBackofficeEventsProducer eventsProducer;

    /** receivedAt, adjustedAt. */
    private final Clock clock;

    /**
     * Constructor.
     */
    public InventoryBackofficeServiceImpl(
            InventoryPositionRepository inventoryPositionRepository,
            InventoryBackofficeEventsProducer eventsProducer,
            Clock clock) {
        this.inventoryPositionRepository = inventoryPositionRepository;
        this.eventsProducer = eventsProducer;
        this.clock = clock;
    }

    public InventoryPosition createInventoryPosition(CreateInventoryPositionInput input) {

        log.debug("Request createInventoryPosition: {}", input);
        if (inventoryPositionRepository.findBySku(input.getSku()).isPresent()) {
            // ADR 0002: a duplicate sku throws
            throw new IllegalStateException("InventoryPosition already exists for sku " + input.getSku());
        }
        var inventoryPosition = new InventoryPosition();
        inventoryPosition.setSku(input.getSku());
        inventoryPosition.setAvailableQuantity(input.getInitialQuantity());
        inventoryPosition.setReservedQuantity(0);
        inventoryPosition.setSoldQuantity(0);
        return inventoryPositionRepository.save(inventoryPosition);
    }

    public InventoryPosition receiveStock(ReceiveStockInput input) {

        log.debug("Request receiveStock: {}", input);

        // ADR 0002: an unknown sku throws
        var inventoryPosition = inventoryPositionRepository
                .findBySku(input.getSku())
                .orElseThrow(() -> new IllegalStateException("InventoryPosition not found for sku " + input.getSku()));
        inventoryPosition.setAvailableQuantity(inventoryPosition.getAvailableQuantity() + input.getQuantity());
        inventoryPosition = inventoryPositionRepository.save(inventoryPosition);
        var receivedAt = clock.instant();
        // emit events
        var stockReceived = eventsMapper.asStockReceived(
                inventoryPosition, input.getQuantity(), input.getReason(), input.getReference(), receivedAt);
        eventsProducer.onStockReceived(stockReceived, new InventoryBackofficeEventsProducer.StockReceivedHeaders());
        return inventoryPosition;
    }

    public InventoryPosition adjustStock(AdjustStockInput input) {

        log.debug("Request adjustStock: {}", input);

        // ADR 0002: an unknown sku throws
        var inventoryPosition = inventoryPositionRepository
                .findBySku(input.getSku())
                .orElseThrow(() -> new IllegalStateException("InventoryPosition not found for sku " + input.getSku()));
        var available = inventoryPosition.getAvailableQuantity() + input.getQuantityDelta();
        if (available < 0) {
            // ADR 0002: an adjustment below 0 throws
            throw new IllegalStateException(
                    "adjustStock would take availableQuantity below 0 for sku " + input.getSku());
        }
        inventoryPosition.setAvailableQuantity(available);
        inventoryPosition = inventoryPositionRepository.save(inventoryPosition);
        var adjustedAt = clock.instant();
        // emit events
        var stockAdjusted = eventsMapper.asStockAdjusted(
                inventoryPosition, input.getQuantityDelta(), input.getReason(), input.getReference(), adjustedAt);
        eventsProducer.onStockAdjusted(stockAdjusted, new InventoryBackofficeEventsProducer.StockAdjustedHeaders());
        return inventoryPosition;
    }
}
