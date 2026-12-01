package com.arcadiaeditions.catalog.inventory.config;

import com.arcadiaeditions.catalog.inventory.infrastructure.payments.client.PaymentsProcessingApi;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.support.BasicAuthenticationInterceptor;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/** REST client of Payments Processing (getPaymentStatus), from the interface generated from its openapi.yml. */
@Configuration
@EnableConfigurationProperties(PaymentsProcessingClientConfiguration.PaymentsProcessingClientProperties.class)
public class PaymentsProcessingClientConfiguration {

    /** arcadia.clients.payments-processing.* in application.yml. */
    @ConfigurationProperties("arcadia.clients.payments-processing")
    public record PaymentsProcessingClientProperties(
            String baseUrl, String username, String password, Duration connectTimeout, Duration readTimeout) {

        public PaymentsProcessingClientProperties {
            connectTimeout = connectTimeout != null ? connectTimeout : Duration.ofSeconds(2);
            readTimeout = readTimeout != null ? readTimeout : Duration.ofSeconds(5);
        }
    }

    @Bean
    public PaymentsProcessingApi paymentsProcessingApi(PaymentsProcessingClientProperties props) {
        // bounded: a hanging payments service must throw, so the next timer tick retries (G-19)
        var requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(props.connectTimeout()).build());
        requestFactory.setReadTimeout(props.readTimeout());
        RestClient restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl(props.baseUrl())
                .requestInterceptor(new BasicAuthenticationInterceptor(props.username(), props.password()))
                .build();
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(restClient))
                .build()
                .createClient(PaymentsProcessingApi.class);
    }
}
