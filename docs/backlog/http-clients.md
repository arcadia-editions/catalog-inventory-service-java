# HTTP clients for synchronous calls

Record of the Payments Processing client (built by T-19 and T-33 of the flow board).

## Why

`place-order-flow.zfl` has steps where this service calls Payments Processing synchronously (`call ...`), and it waits
for the result:

- `expireReservation` calls `getPaymentStatus` (`POST /payments/status`): `NoPaymentResult` or `PaymentStartedResult`.

The contract is
[`payments-processing-api/openapi.yml`](https://github.com/arcadia-editions/payments-processing-api/blob/main/openapi.yml).

**Done (T-19, T-33).** The contract is published (service-all 0.2.0); the client is built as described below.

## What was built

1. **Generated client interface.** A second `openapi-generator-maven-plugin` execution in `pom.xml`
   (`generate-payments-processing-client`) reads `openapi.yml` from the released
   `payments-processing:service-all:0.2.0` jar (plugin dependency, on the classpath), never `refs/heads/main`.
   `spring-http-interface`, `FILTER=operationId:getPaymentStatus`, `modelNameSuffix` `DTO`, `generateSupportingFiles` `false`.
   Package: `${basePackage}.infrastructure.payments.client` (inside `infrastructure`, because `ArchitectureTest` lets
   infrastructure reach only itself, `core.outbound` and models; not `${basePackage}.clients.payments`). Generated into
   `target/`: never edit.

2. **`config.PaymentsProcessingClientConfiguration`** binds `arcadia.clients.payments-processing.*` and builds a
   `RestClient` (basic auth, `JdkClientHttpRequestFactory`) with a **connect timeout (default 2 s) and a read timeout
   (default 5 s)**. A hanging payments service makes `getPaymentStatus` throw, so the next timer tick retries (grill G-19)
   instead of blocking the scheduler thread with a transaction open.

3. **Adapter.** `infrastructure.payments.PaymentsProcessingClientAdapter` implements the outbound port
   `core.outbound.payments.PaymentsProcessingClient` over the generated interface and maps `NoPaymentResult` /
   `PaymentStartedResult` by hand (no MapStruct). Other HTTP errors and timeouts are technical failures (exception).

4. **Tests.** `PaymentsProcessingClientAdapterTest` (MockRestServiceServer against the 0.2.0 contract, and a socket that
   never answers for the timeouts). Core tests use the in-memory `PaymentsProcessingClientStub`.

## Runtime

| Property | Env var | Local default | docker-compose |
|---|---|---|---|
| `arcadia.clients.payments-processing.base-url` | `PAYMENTS_PROCESSING_URL` | `http://localhost:8103/api` | `http://payments-processing-service:8103/api` |
| `arcadia.clients.payments-processing.username` / `password` | `PAYMENTS_PROCESSING_USERNAME` / `PAYMENTS_PROCESSING_PASSWORD` | `admin` / `password` | same |
| `arcadia.clients.payments-processing.connect-timeout` / `read-timeout` | `PAYMENTS_PROCESSING_CONNECT_TIMEOUT` / `PAYMENTS_PROCESSING_READ_TIMEOUT` | `PT2S` / `PT5S` | same |

Ports of every service: `arcadia-editions-microservices-compose/README.md`.
