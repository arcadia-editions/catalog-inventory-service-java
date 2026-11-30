package com.arcadiaeditions.catalog.inventory.infrastructure.payments.inmemory;

import static org.junit.jupiter.api.Assertions.*;

import com.arcadiaeditions.catalog.inventory.config.ServicesInMemoryConfig;
import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentStatusResult;
import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentsProcessingClient;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** In-memory stub of payments getPaymentStatus (POST /payments/status), C-11 (ORD-011) by orderId. */
class PaymentsProcessingClientStubTest {

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();
    PaymentsProcessingClientStub paymentsProcessingClient = context.paymentsProcessingClient();

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    @Test
    void wiredAsThePortInServicesInMemoryConfig() {
        PaymentsProcessingClient port = context.paymentsProcessingClient();
        assertSame(paymentsProcessingClient, port);
    }

    @Test
    void noPaymentByDefault() {
        var result = paymentsProcessingClient.getPaymentStatus("ORD-011");

        var noPayment = assertInstanceOf(PaymentStatusResult.NoPaymentResult.class, result);
        assertEquals("ORD-011", noPayment.orderId());
        assertEquals(List.of("ORD-011"), paymentsProcessingClient.getRequestedOrderIds());
    }

    @Test
    void startedWhenAPaymentExistsForTheOrder() {
        paymentsProcessingClient.givenPaymentStarted("ORD-011", "AUTHORIZATION_REQUESTED");

        var result = paymentsProcessingClient.getPaymentStatus("ORD-011");

        var started = assertInstanceOf(PaymentStatusResult.PaymentStartedResult.class, result);
        assertEquals("ORD-011", started.orderId());
        assertEquals("AUTHORIZATION_REQUESTED", started.status());
        // other orders still have no payment
        assertInstanceOf(
                PaymentStatusResult.NoPaymentResult.class, paymentsProcessingClient.getPaymentStatus("ORD-002"));
    }

    @Test
    void reloadTestDataResetsTheStub() {
        paymentsProcessingClient.givenPaymentStarted("ORD-011", "AUTHORIZED");
        paymentsProcessingClient.getPaymentStatus("ORD-011");

        context.reloadTestData();

        assertTrue(paymentsProcessingClient.getRequestedOrderIds().isEmpty());
        assertInstanceOf(
                PaymentStatusResult.NoPaymentResult.class, paymentsProcessingClient.getPaymentStatus("ORD-011"));
    }
}
