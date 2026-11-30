package com.arcadiaeditions.catalog.inventory.infrastructure.payments;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentStatusResult;
import com.arcadiaeditions.catalog.inventory.infrastructure.payments.client.PaymentsProcessingApi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/** The adapter over the generated client, against a stub of POST /payments/status (payments openapi.yml 0.2.0). */
class PaymentsProcessingClientAdapterTest {

    MockRestServiceServer server;
    PaymentsProcessingClientAdapter adapter;

    @BeforeEach
    void setUp() {
        var builder = RestClient.builder().baseUrl("http://payments/api");
        server = MockRestServiceServer.bindTo(builder).build();
        var api = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(builder.build()))
                .build()
                .createClient(PaymentsProcessingApi.class);
        adapter = new PaymentsProcessingClientAdapter(api);
    }

    @Test
    void noPayment() {
        server.expect(requestTo("http://payments/api/payments/status"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.orderId").value("ORD-011"))
                .andRespond(withStatus(HttpStatus.CREATED)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"outcome\":\"NO_PAYMENT\",\"noPayment\":{\"orderId\":\"ORD-011\"}}"));

        var result = adapter.getPaymentStatus("ORD-011");

        assertEquals(new PaymentStatusResult.NoPaymentResult("ORD-011"), result);
        server.verify();
    }

    @Test
    void started() {
        server.expect(requestTo("http://payments/api/payments/status"))
                .andRespond(
                        withStatus(HttpStatus.CREATED)
                                .contentType(MediaType.APPLICATION_JSON)
                                .body(
                                        "{\"outcome\":\"STARTED\",\"started\":{\"orderId\":\"ORD-011\",\"status\":\"AUTHORIZED\"}}"));

        var result = adapter.getPaymentStatus("ORD-011");

        assertEquals(new PaymentStatusResult.PaymentStartedResult("ORD-011", "AUTHORIZED"), result);
    }

    @Test
    void httpErrorIsATechnicalFailure() {
        server.expect(requestTo("http://payments/api/payments/status")).andRespond(withServerError());

        assertThrows(HttpServerErrorException.class, () -> adapter.getPaymentStatus("ORD-011"));
    }
}
