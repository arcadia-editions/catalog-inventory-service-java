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
 * Test controller for InventoryBackofficeApiController.
 */
public class InventoryBackofficeApiControllerTest {

    private final Logger log = LoggerFactory.getLogger(getClass());

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();

    InventoryBackofficeApiController controller =
            new InventoryBackofficeApiController(context.inventoryBackofficeService());

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    @Test
    public void createInventoryPositionTest() {
        var reqBody = new CreateInventoryPositionInputDTO();
        reqBody.setSku("SKU-099");
        reqBody.setInitialQuantity(25);
        var response = controller.createInventoryPosition(reqBody);
        Assertions.assertEquals(201, response.getStatusCode().value());
        var body = response.getBody();
        Assertions.assertNotNull(body);
        Assertions.assertEquals("SKU-099", body.getSku());
        Assertions.assertEquals(25, body.getAvailableQuantity());
        Assertions.assertEquals(0, body.getReservedQuantity());
        Assertions.assertEquals(0, body.getSoldQuantity());
    }

    @Test
    public void receiveStockTest() {
        var reqBody = new ReceiveStockInputDTO();
        reqBody.setSku("SKU-001");
        reqBody.setQuantity(5);
        reqBody.setReason("restock");
        var response = controller.receiveStock("SKU-001", reqBody);
        Assertions.assertEquals(201, response.getStatusCode().value());
        var body = response.getBody();
        Assertions.assertNotNull(body);
        Assertions.assertEquals("SKU-001", body.getSku());
        Assertions.assertEquals(14, body.getAvailableQuantity());
    }

    @Test
    public void adjustStockTest() {
        var reqBody = new AdjustStockInputDTO();
        reqBody.setQuantityDelta(-3);
        reqBody.setReason(StockAdjustmentReasonDTO.DAMAGED);
        var response = controller.adjustStock("SKU-001", reqBody);
        Assertions.assertEquals(201, response.getStatusCode().value());
        var body = response.getBody();
        Assertions.assertNotNull(body);
        Assertions.assertEquals("SKU-001", body.getSku());
        Assertions.assertEquals(6, body.getAvailableQuantity());
    }
}
