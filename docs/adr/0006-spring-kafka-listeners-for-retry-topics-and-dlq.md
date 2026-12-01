# 0006. Consumers use Spring Kafka listeners for retry topics and DLQ

Status: accepted, 2026-11-30 (decided by the person during the place-order-flow AFK loop; board task T-39)

## Context

This service reads four payments events: PaymentDeclined, PaymentRetryExhausted, PaymentVoided and
PaymentVoidFailed. Each one calls `releaseStock`. Today the generated Spring Cloud Stream function consumers in
`asyncapi.client` receive them through the Kafka binder. A message that fails is logged and thrown back to the
binder. No retry and no DLQ are configured.

The contract (`catalog-inventory-api/asyncapi-client.yml`) asks for more. Each receive operation declares
`x-error-topics`:

- `addressTemplate: "${groupId}.__.${channel.address}.${suffix}"`
- three **non-blocking retry topics** with suffixes `retry-5s`, `retry-30s` and `retry-5m`, using the shared `silver`
  retry topic configuration;
- a **DLQ** with the shared `compliance` configuration (`api-contract-commons/asyncapi-error-topics.yml`).

The Spring Cloud Stream Kafka binder only offers blocking, in-memory retry (`maxAttempts`, back-off) and one DLQ.
It has no retry topics. The generated consumer can only route an exception type to a DLQ through
`dead-letter-queue-error-map`. Non-blocking retry topics need Spring Kafka (`@RetryableTopic` /
`RetryTopicConfiguration`).

## Decision

- **Consumers** move to Spring Kafka `@KafkaListener` listeners with non-blocking retry topics and a DLQ.
  **Producers stay on Spring Cloud Stream** with the transactional outbox (ADR 0003). Both use the same
  `spring.kafka` serializer settings (ADR 0004).
- The generated interfaces `asyncapi.client.I<Event>ConsumerService` and our implementations in `adapters.events`
  stay as they are. A listener class (in `adapters.events`) receives the Avro record, builds the generated headers
  object and calls the same consumer service. The generated SCS function consumers are no longer bound: they are
  removed from `spring.cloud.function.definition` and their `-in-0` bindings are removed.
- **Topic names** follow the contract's `addressTemplate`, with `groupId` = `catalog_inventory`:
  - `catalog_inventory.__.<address>.retry-5s`
  - `catalog_inventory.__.<address>.retry-30s`
  - `catalog_inventory.__.<address>.retry-5m`
  - `catalog_inventory.__.<address>.dlq`

  `<address>` is the source topic, for example `payments-processing.payment-void-failed.event.avro.v1`. The contract
  does not name the DLQ suffix, so this service uses `dlq`.
- **Delays** are 5 s, 30 s and 5 min: four attempts in total, then the DLQ. They are properties under
  `arcadia.kafka.consumer-retry.*`, so tests can use short delays. Messages in the DLQ keep the original payload and
  Spring Kafka's exception headers.
- **What is retried:** technical failures, such as the database being unavailable. Exceptions that cannot succeed on
  retry go straight to the DLQ: deserialization errors, and `IllegalArgumentException` / `IllegalStateException` from
  the domain. `releaseStock` is idempotent, because a no-op release publishes nothing (ADR 0002), so a retried
  message does no harm.
- The consumer group stays `catalog_inventory`, with `auto.offset.reset: earliest`.

## Consequences

- The contract's error topics are honoured. A failing payments message no longer blocks its partition, and it no
  longer disappears without a trace.
- Two messaging styles live in one service: SCS for producers, Spring Kafka for consumers. The overlay must say which
  is which.
- The generated SCS consumers stay in `target/` unused until the generator can emit Spring Kafka listeners. Then
  these hand-written listeners are replaced by generated ones.
- In production the platform creates the 16 retry and DLQ topics (4 source topics x 3 retry + DLQ) from the contract's
  `silver` / `compliance` configurations before deploy; the service does not (`auto-create-topics: false`). In tests
  Spring Kafka creates them (`autoCreateTopics`, 1 partition). Spring Kafka checks that the source partition exists in
  the destination topic and, if not, lets the producer pick it by key, so retry/DLQ topics may have fewer partitions
  than the source.
- Retry topics add up to about 5.5 min of delay before a message reaches the DLQ.
