package com.arcadiaeditions.catalog.inventory.core.application.mappers;

import com.arcadiaeditions.catalog.inventory.core.domain.*;
import com.arcadiaeditions.catalog.inventory.core.inbound.dtos.*;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.factory.Mappers;

@Mapper(uses = {BaseMapper.class})
public interface EventsMapper {

    EventsMapper INSTANCE = Mappers.getMapper(EventsMapper.class);

    com.arcadiaeditions.catalog.inventory.events.avro.StockAdjusted asStockAdjusted(
            InventoryPosition inventoryPosition,
            Integer quantityDelta,
            StockAdjustmentReason reason,
            String reference,
            java.time.Instant adjustedAt);

    @Mapping(target = "items", source = "reservations")
    com.arcadiaeditions.catalog.inventory.events.avro.StockReservationConfirmed asStockReservationConfirmed(
            String orderId, java.time.Instant confirmedAt, java.util.List<StockReservation> reservations);

    com.arcadiaeditions.catalog.inventory.events.avro.StockReleased asStockReleased(StockReservation stockReservation);

    @Mapping(target = "items", source = "reservations")
    com.arcadiaeditions.catalog.inventory.events.avro.StockReleased asStockReleased(
            String orderId,
            StockReleaseReason reason,
            java.time.Instant releasedAt,
            java.util.List<StockReservation> reservations);

    com.arcadiaeditions.catalog.inventory.events.avro.StockReleaseReason asStockReleaseReason(
            StockReleaseReason stockReleaseReason);

    com.arcadiaeditions.catalog.inventory.events.avro.StockAdjustmentReason asStockAdjustmentReason(
            StockAdjustmentReason stockAdjustmentReason);

    com.arcadiaeditions.catalog.inventory.events.avro.StockReceived asStockReceived(
            InventoryPosition inventoryPosition,
            Integer quantity,
            String reason,
            String reference,
            java.time.Instant receivedAt);
}
