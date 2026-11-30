package com.arcadiaeditions.catalog.inventory.infrastructure.payments;

import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentStatusResult;
import com.arcadiaeditions.catalog.inventory.core.outbound.payments.PaymentsProcessingClient;
import com.arcadiaeditions.catalog.inventory.infrastructure.payments.client.PaymentsProcessingApi;
import com.arcadiaeditions.catalog.inventory.infrastructure.payments.client.dtos.GetPaymentStatusInputDTO;
import com.arcadiaeditions.catalog.inventory.infrastructure.payments.client.dtos.GetPaymentStatusResultDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** {@link PaymentsProcessingClient} over the REST client generated from payments-processing openapi.yml. */
@Component
public class PaymentsProcessingClientAdapter implements PaymentsProcessingClient {

    private final Logger log = LoggerFactory.getLogger(getClass());

    private final PaymentsProcessingApi paymentsProcessingApi;

    public PaymentsProcessingClientAdapter(PaymentsProcessingApi paymentsProcessingApi) {
        this.paymentsProcessingApi = paymentsProcessingApi;
    }

    @Override
    public PaymentStatusResult getPaymentStatus(String orderId) {
        log.debug("Request getPaymentStatus: {}", orderId);
        // HTTP errors (4xx/5xx) are thrown by the RestClient: technical failures
        var response = paymentsProcessingApi.getPaymentStatus(new GetPaymentStatusInputDTO(orderId));
        GetPaymentStatusResultDTO body = response.getBody();
        if (body == null || body.getOutcome() == null) {
            throw new IllegalStateException("getPaymentStatus for " + orderId + " answered without outcome");
        }
        return switch (body.getOutcome()) {
            case NO_PAYMENT -> new PaymentStatusResult.NoPaymentResult(orderId);
            case STARTED ->
                new PaymentStatusResult.PaymentStartedResult(
                        orderId,
                        body.getStarted() != null && body.getStarted().getStatus() != null
                                ? body.getStarted().getStatus().getValue()
                                : null);
        };
    }
}
