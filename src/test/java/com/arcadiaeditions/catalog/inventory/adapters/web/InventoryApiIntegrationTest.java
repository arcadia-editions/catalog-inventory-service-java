package com.arcadiaeditions.catalog.inventory.adapters.web;

import static org.springframework.http.HttpMethod.*;

import com.arcadiaeditions.catalog.inventory.adapters.web.dtos.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/**
 * Integration tests for the {@link InventoryApi} REST controller.
 */
public class InventoryApiIntegrationTest extends BaseWebTestClientTest {

    /**
     * Test: reserveStock for OK.
     */
    @Test
    public void testReserveStock_201() {
        String requestBody = """
            {
              "orderId" : "ORD-IT-NEW",
              "items" : [ {
                "sku" : "SKU-002",
                "quantity" : 2
              } ]
            }
        """;

        webTestClient
                .method(POST)
                .uri("/api/inventory/reservations/reserve")
                .accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(requestBody)
                .exchange()
                .expectStatus()
                .isEqualTo(201)
                .expectHeader()
                .contentType(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.outcome")
                .isEqualTo("RESERVED")
                .jsonPath("$.reserved.orderId")
                .isEqualTo("ORD-IT-NEW")
                .jsonPath("$.reserved.expiresAt")
                .isNotEmpty()
                .jsonPath("$.reserved.reservations.length()")
                .isEqualTo(1)
                .jsonPath("$.unavailable")
                .doesNotExist();
    }

    /**
     * Test: reserveStock answers UNAVAILABLE with the short lines (C-13, C-14, unknown sku).
     */
    @Test
    public void testReserveStockUnavailable() {
        String requestBody = """
            {
              "orderId" : "ORD-IT-GONE",
              "items" : [ {
                "sku" : "SKU-002",
                "quantity" : 2
              }, {
                "sku" : "SKU-005",
                "quantity" : 2
              }, {
                "sku" : "SKU-099",
                "quantity" : 1
              } ]
            }
        """;

        webTestClient
                .method(POST)
                .uri("/api/inventory/reservations/reserve")
                .accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(requestBody)
                .exchange()
                .expectStatus()
                .isEqualTo(201)
                .expectBody()
                .jsonPath("$.outcome")
                .isEqualTo("UNAVAILABLE")
                .jsonPath("$.reserved")
                .doesNotExist()
                .jsonPath("$.unavailable.orderId")
                .isEqualTo("ORD-IT-GONE")
                .jsonPath("$.unavailable.unavailableItems.length()")
                .isEqualTo(2)
                .jsonPath("$.unavailable.unavailableItems[0].sku")
                .isEqualTo("SKU-005")
                .jsonPath("$.unavailable.unavailableItems[0].requestedQuantity")
                .isEqualTo(2)
                .jsonPath("$.unavailable.unavailableItems[0].availableQuantity")
                .isEqualTo(1)
                .jsonPath("$.unavailable.unavailableItems[1].sku")
                .isEqualTo("SKU-099")
                .jsonPath("$.unavailable.unavailableItems[1].availableQuantity")
                .isEqualTo(0);
    }

    /**
     * Test: reserveStock for Invalid request.
     */
    @Test
    public void testReserveStock_400() {
        // orderId is required (@NotNull on ReserveStockInputDTO). Null is an invalid request.
        String requestBody = """
            {
              "orderId" : null,
              "items" : [ {
                "sku" : "sku-kc38rm",
                "quantity" : 41
              } ]
            }
        """;

        webTestClient
                .method(POST)
                .uri("/api/inventory/reservations/reserve")
                .accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(requestBody)
                .exchange()
                .expectStatus()
                .isEqualTo(400);
    }

    /**
     * Test: Returns CONFIRMED with no change when every line is already CONFIRMED (redelivery). for OK.
     */
    @Test
    public void testConfirmStockReservation_201() {
        String requestBody = """
            {
              "orderId" : "ORD-001"
            }
        """;

        webTestClient
                .method(POST)
                .uri("/api/inventory/reservations/confirm")
                .accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(requestBody)
                .exchange()
                .expectStatus()
                .isEqualTo(201)
                .expectHeader()
                .contentType(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.outcome")
                .isEqualTo("CONFIRMED")
                .jsonPath("$.confirmed.orderId")
                .isEqualTo("ORD-001")
                .jsonPath("$.confirmed.confirmedAt")
                .isNotEmpty()
                .jsonPath("$.notHeld")
                .doesNotExist();
    }

    /**
     * Test: Returns CONFIRMED with no change when every line is already CONFIRMED (redelivery). for Invalid request.
     */
    @Test
    public void testConfirmStockReservation_400() {
        // orderId is required (@NotNull on ConfirmStockReservationInputDTO). Null is an invalid request.
        String requestBody = """
            {
              "orderId" : null
            }
        """;

        webTestClient
                .method(POST)
                .uri("/api/inventory/reservations/confirm")
                .accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(requestBody)
                .exchange()
                .expectStatus()
                .isEqualTo(400);
    }
}
