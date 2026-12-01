package com.arcadiaeditions.catalog.inventory.config;

import com.arcadiaeditions.catalog.inventory.adapters.events.PaymentsEventsKafkaListener;
import io.confluent.kafka.serializers.KafkaAvroSerializer;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.retrytopic.DestinationTopic;
import org.springframework.kafka.retrytopic.RetryTopicComponentFactory;
import org.springframework.kafka.retrytopic.RetryTopicConfiguration;
import org.springframework.kafka.retrytopic.RetryTopicConfigurationBuilder;
import org.springframework.kafka.retrytopic.RetryTopicNamesProviderFactory;
import org.springframework.kafka.retrytopic.SameIntervalTopicReuseStrategy;
import org.springframework.kafka.retrytopic.SuffixingRetryTopicNamesProviderFactory.SuffixingRetryTopicNamesProvider;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;
import org.springframework.util.Assert;
import org.springframework.util.backoff.BackOffExecution;

/**
 * Non-blocking retry topics and DLQ of the payments consumers (ADR 0006, asyncapi-client.yml {@code x-error-topics}).
 *
 * <p>Topic names follow the contract's {@code addressTemplate} {@code ${groupId}.__.${channel.address}.${suffix}}:
 * {@code <group>.__.<address>.retry-5s}, {@code .retry-30s}, {@code .retry-5m} and {@code .dlq}. Delays come from
 * {@code arcadia.kafka.consumer-retry.delays}. Deserialization errors (Spring Kafka fatal defaults),
 * {@link IllegalArgumentException} and {@link IllegalStateException} skip the retries and go straight to the DLQ.
 * Retry and DLQ records keep the original payload: Avro records are written with the Confluent serializer, the raw
 * bytes of a record that could not be deserialized as they came.
 */
@Configuration
@EnableConfigurationProperties(KafkaConsumersConfiguration.ConsumerRetryProperties.class)
public class KafkaConsumersConfiguration implements DisposableBean {

    /** x-error-topics retrySuffixes, one per delay, in order. */
    static final List<String> RETRY_SUFFIXES = List.of("retry-5s", "retry-30s", "retry-5m");

    /** The contract does not name the DLQ suffix (ADR 0006). */
    static final String DLQ_SUFFIX = "dlq";

    /** arcadia.kafka.consumer-retry.* in application.yml. */
    @ConfigurationProperties("arcadia.kafka.consumer-retry")
    public record ConsumerRetryProperties(List<Duration> delays, boolean autoCreateTopics) {

        public ConsumerRetryProperties {
            delays = delays != null
                    ? delays
                    : List.of(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMinutes(5));
        }
    }

    private DefaultKafkaProducerFactory<String, Object> retryProducerFactory;

    @Bean
    public RetryTopicConfiguration paymentsRetryTopicConfiguration(
            KafkaProperties kafkaProperties, ConsumerRetryProperties retryProperties) {
        List<Long> delays =
                retryProperties.delays().stream().map(Duration::toMillis).toList();
        Assert.isTrue(
                delays.size() == RETRY_SUFFIXES.size(),
                "arcadia.kafka.consumer-retry.delays needs one delay per retry topic " + RETRY_SUFFIXES);

        RetryTopicConfigurationBuilder builder = RetryTopicConfigurationBuilder.newInstance()
                .includeTopics(PaymentsEventsKafkaListener.TOPICS)
                .maxAttempts(delays.size() + 1)
                .customBackoff(() -> {
                    Iterator<Long> next = delays.iterator();
                    return () -> next.hasNext() ? next.next() : BackOffExecution.STOP;
                })
                .suffixTopicsWithIndexValues()
                .sameIntervalTopicReuseStrategy(SameIntervalTopicReuseStrategy.MULTIPLE_TOPICS)
                .notRetryOn(List.of(IllegalArgumentException.class, IllegalStateException.class))
                .traversingCauses();
        if (retryProperties.autoCreateTopics()) {
            builder.autoCreateTopics(true, 1, (short) -1);
        } else {
            builder.doNotAutoCreateRetryTopics();
        }
        return builder.create(retryKafkaTemplate(kafkaProperties));
    }

    /** Names the retry and DLQ topics after the contract's addressTemplate. */
    @Bean
    public RetryTopicComponentFactory retryTopicComponentFactory(KafkaProperties kafkaProperties) {
        String groupId = kafkaProperties.getConsumer().getGroupId();
        Assert.hasText(groupId, "spring.kafka.consumer.group-id is the ${groupId} of the retry and DLQ topic names");
        return new RetryTopicComponentFactory() {
            @Override
            public RetryTopicNamesProviderFactory retryTopicNamesProviderFactory() {
                return properties -> new ContractRetryTopicNamesProvider(properties, groupId);
            }
        };
    }

    /**
     * Topic names {@code <group>.__.<address>.<suffix>}; endpoint ids and consumer groups keep Spring Kafka's suffixing
     * ({@code -retry-<n>}, {@code -dlt}).
     */
    static class ContractRetryTopicNamesProvider extends SuffixingRetryTopicNamesProvider {

        private final DestinationTopic.Properties properties;
        private final String groupId;

        ContractRetryTopicNamesProvider(DestinationTopic.Properties properties, String groupId) {
            super(properties);
            this.properties = properties;
            this.groupId = groupId;
        }

        @Override
        public String getTopicName(String topic) {
            if (properties.isMainEndpoint()) {
                return topic;
            }
            return groupId + ".__." + topic + "." + suffix();
        }

        private String suffix() {
            if (properties.isDltTopic()) {
                return DLQ_SUFFIX;
            }
            // suffixTopicsWithIndexValues: "-retry-<index>"
            String suffix = properties.suffix();
            int index = Integer.parseInt(suffix.substring(suffix.lastIndexOf('-') + 1));
            return RETRY_SUFFIXES.get(index);
        }
    }

    /** Avro records with the Confluent serializer; raw bytes (a record that could not be deserialized) as they are. */
    private KafkaTemplate<String, Object> retryKafkaTemplate(KafkaProperties kafkaProperties) {
        Map<Class<?>, Serializer<?>> delegates = new LinkedHashMap<>();
        delegates.put(byte[].class, new ByteArraySerializer());
        delegates.put(SpecificRecord.class, new KafkaAvroSerializer());
        @SuppressWarnings("unchecked")
        Serializer<Object> valueSerializer =
                (Serializer<Object>) (Serializer<?>) new DelegatingByTypeSerializer(delegates, true);
        retryProducerFactory = new DefaultKafkaProducerFactory<>(
                kafkaProperties.buildProducerProperties(), new StringSerializer(), valueSerializer);
        return new KafkaTemplate<>(retryProducerFactory);
    }

    @Override
    public void destroy() {
        if (retryProducerFactory != null) {
            retryProducerFactory.destroy();
        }
    }
}
