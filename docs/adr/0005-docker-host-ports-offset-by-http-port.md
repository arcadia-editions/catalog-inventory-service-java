# 0005. Test Docker host ports are offset by 100 × the HTTP port's last digit

Status: accepted, 2026-11-30 (decided by the person during the place-order-flow AFK loop; board task T-37)

## Context

Several Arcadia services run their integration tests on the same machine at once, each starting its docker-compose
stack with Testcontainers. All of them published the default host ports 5432 (PostgreSQL), 9092 (Kafka),
8081 (Schema Registry) and 2181 (ZooKeeper). Two things went wrong:

- Test runs failed with `Bind for 0.0.0.0:5432 failed: port is already allocated` whenever another project's stack
  was up. Two slice reviews in a row could not run the integration suite, and waiting for free ports did not help,
  because another project's stack came back within seconds.
- `DockerComposeInitializer` skips Testcontainers when the ports are already open. Tests then ran against another
  project's PostgreSQL and Kafka, and a broker shared with payments-processing could hand our consumers its test
  messages.

We rejected a lock across projects: it serializes every integration run on the machine. A plain `+X` offset puts
Schema Registry on 808X, which other services use as HTTP ports. Local development is not affected: one developer
runs one stack at a time, and other services expect the defaults there.

## Decision

- **Only the test stack moves.** `docker compose up` and the default profile keep 5432 / 9092 / 8081 / 2181.
- X = the last digit of the service's HTTP port (`server.port`). This service is 8102, so X = 2.
- Test host port = default port + 100 × X. Only host-side ports change. Ports inside the compose network
  (`kafka:19093`, `zookeeper:2181`, `schema-registry:8081`) stay as they are.

| service | default (local dev) | tests (X = 2) | compose variable |
|---|---|---|---|
| PostgreSQL | 5432 | 5632 | `POSTGRES_PORT` |
| Kafka, external listener (advertised `${HOST:-localhost}`) | 9092 | 9292 | `KAFKA_PORT` |
| Kafka, second host mapping | 19092 | 19292 | `KAFKA_PORT_2` |
| Schema Registry | 8081 | 8281 | `SCHEMA_REGISTRY_PORT` |
| ZooKeeper | 2181 | 2381 | `ZOOKEEPER_PORT` |

- `docker-compose.yml` publishes each host port as `${VAR:-default}`. Kafka's advertised external listener uses the
  same variable, because clients must be told the host port.
- `DockerComposeInitializer` sets the test values with `withEnv`, probes them in its "already running" check, and
  exports `DATASOURCE_URL`, `KAFKA_BOOTSTRAP_SERVERS` and `SCHEMA_REGISTRY_URL`. `application-test.yml` and the test
  fallbacks use the test ports.
- These stay at the defaults: `application-default.yml`, the `SCHEMA_REGISTRY_URL` fallback in `application.yml`
  (ADR 0004).
- For X = 0 to 9 no test port falls on 808X or 810X. Two services must not share the same X.
- The other services adopt the same rule in their own repositories: 8101 → +100, 8103 → +300, 8104 → +400, 8105 → +500.

## Consequences

- This service's tests no longer clash with the other services' test stacks, and they no longer reuse a foreign
  stack by accident. Until every service applies the rule, services still on the default ports can clash with each
  other, but not with this one.
- A local stack on the default ports (`docker compose up`) and a test run can be up at the same time.
- AFK prompts and routing that wait for free ports check the test ports 5632, 9292, 8281 and 2381.
