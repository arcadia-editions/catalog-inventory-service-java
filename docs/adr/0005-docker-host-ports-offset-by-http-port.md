# 0005. Docker host ports are offset by 100 × the HTTP port's last digit

Status: accepted, 2026-11-30 (decided by the person during the place-order-flow AFK loop; board task T-37)

## Context

Several Arcadia services run their docker-compose stacks (Testcontainers in the integration tests, and local dev)
on the same machine at once. All of them published the default host ports 5432 (PostgreSQL), 9092 (Kafka),
8081 (Schema Registry) and 2181 (ZooKeeper). Two things went wrong:

- Test runs failed with `Bind for 0.0.0.0:5432 failed: port is already allocated` whenever another project's stack
  was up. Two slice reviews in a row could not run the integration suite, and waiting for free ports did not help,
  because another project's stack came back within seconds.
- `DockerComposeInitializer` skips Testcontainers when the ports are already open. Tests then ran against another
  project's PostgreSQL and Kafka, and a broker shared with payments-processing could hand our consumers its test
  messages.

We rejected a lock across projects: it serializes every integration run on the machine. A plain `+X` offset puts
Schema Registry on 808X, which other services use as HTTP ports.

## Decision

- X = the last digit of the service's HTTP port (`server.port`). This service is 8102, so X = 2.
- Host port = default port + 100 × X. Only host-side ports change. Ports inside the compose network
  (`kafka:19093`, `zookeeper:2181`, `schema-registry:8081`) stay as they are.

| service | default | this service (X = 2) |
|---|---|---|
| PostgreSQL | 5432 | 5632 |
| Kafka, external listener (advertised `${HOST:-localhost}`) | 9092 | 9292 |
| Kafka, second host mapping | 19092 | 19292 |
| Schema Registry | 8081 | 8281 |
| ZooKeeper | 2181 | 2381 |

- For X = 0 to 9 no port falls on 808X or 810X. Two services must not share the same X.
- `DockerComposeInitializer` probes the new host ports in its "already running" check. It exports
  `DATASOURCE_URL`, `KAFKA_BOOTSTRAP_SERVERS` and `SCHEMA_REGISTRY_URL`.
- Defaults move to the new ports: `application-test.yml`, `application-default.yml`, the `SCHEMA_REGISTRY_URL`
  fallback in `application.yml` (ADR 0004), and the test fallbacks.
- The other services adopt the same rule in their own repositories: 8101 → +100, 8103 → +300.

## Consequences

- This service's stack no longer clashes with the other services' stacks, and its tests no longer reuse a foreign
  stack by accident. Until every service applies the rule, services still on the default ports can clash with each
  other, but not with this one.
- Local dev connects to the new ports: `docker compose up`, then run the application with the default profile.
  Tools pointed at `localhost:5432` or `localhost:9092` must change.
- AFK prompts and routing that wait for free ports check 5632, 9292, 8281 and 2381.
