package com.arcadiaeditions.catalog.inventory.adapters.web;

import com.arcadiaeditions.catalog.inventory.adapters.web.dtos.*;
import com.arcadiaeditions.catalog.inventory.config.ServicesInMemoryConfig;
import java.math.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Test controller for InventoryApiController.
 */
public class InventoryApiControllerTest {

    private final Logger log = LoggerFactory.getLogger(getClass());

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();

    InventoryApiController controller = new InventoryApiController(context.inventoryService());

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    @Test
    public void reserveStockTest() {
        var reqBody = new ReserveStockInputDTO()
                .orderId("ORD-NEW")
                .items(List.of(new ReserveStockItemInputDTO().sku("SKU-002").quantity(2)));
        var response = controller.reserveStock(reqBody);
        Assertions.assertEquals(201, response.getStatusCode().value());
        Assertions.assertEquals(
                ReserveStockOutcomeDTO.RESERVED, response.getBody().getOutcome());
        Assertions.assertEquals("ORD-NEW", response.getBody().getReserved().getOrderId());
        Assertions.assertEquals(
                1, response.getBody().getReserved().getReservations().size());
    }

    @Test
    public void confirmStockReservationTest() {
        var reqBody = new ConfirmStockReservationInputDTO().orderId("ORD-002");
        var response = controller.confirmStockReservation(reqBody);
        Assertions.assertEquals(201, response.getStatusCode().value());
        Assertions.assertEquals(
                ConfirmStockReservationOutcomeDTO.CONFIRMED, response.getBody().getOutcome());
        Assertions.assertEquals("ORD-002", response.getBody().getConfirmed().getOrderId());
        Assertions.assertNotNull(response.getBody().getConfirmed().getConfirmedAt());
        Assertions.assertNull(response.getBody().getNotHeld());
    }
}
