# PayLink Backend

Bill-payment and digital wallet backend built with Java 21, Spring Boot, PostgreSQL, Docker, and GitHub Actions.

## Quick Start (Docker Compose)

1. Start the application and database:
~~~bash
docker compose up --build
~~~

2. Verify health status:
~~~bash
curl http://localhost:8080/actuator/health
~~~

Phase 1 DevOps pipeline verified.


## Kafka payment notifications (Architecture Evolution)

The payment flow publishes `PaymentNotificationEvent` messages to Apache Kafka topic
`paylink.payment-events` only after the payment database transaction commits. The
Notifications module consumes the topic as consumer group `paylink-notifications`. SMS
and push deliveries are persisted independently, so an SMS provider outage does not roll
back a completed payment. Failed SMS delivery is retried three times and then marked
`UNDELIVERED`.

A single-node Apache Kafka 3.9.0 KRaft broker is included in Docker Compose. The app
container connects to `kafka:9092`; a locally running Spring Boot app connects to
`localhost:29092`. The application provisions these topics on startup:

- `paylink.payment-events`
- `paylink.payment-events.dlq`
- `paylink.reconciliation-events` (reserved for the reconciliation evolution)

Start the full stack with `docker compose up --build`. The Kafka architecture sequence
diagram is `docs/design/payment-notification-kafka-flow.mmd`; the decision and trade-offs
are recorded in `docs/adr/ADR-004-kafka-notifications.md`.

Run the Kafka Hard Case #5 integration test with `./mvnw -Dtest=HardCase5NotificationKafkaIntegrationTest test`.

The Hard Case #5 test uses Embedded Kafka and a PostgreSQL 16 Testcontainers database.
Start Docker Desktop before running it. This is intentional: the real Flyway migrations use
PostgreSQL-specific features (including `TIMESTAMPTZ` and PostgreSQL check constraints),
so H2 is not a valid substitute for this integration test.
