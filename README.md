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

## Kafka Notifications

The local stack includes a single-node Apache Kafka 3.9.0 KRaft broker. Start all components with:

```bash
docker compose up --build
```

Kafka is available to the application at `kafka:9092` and to host tools at `localhost:9092`. Kafka UI is available at `http://localhost:8090`. The application creates these topics on startup:

- `paylink.payment-events` — completed, failed and unknown payment events.
- `paylink.payment-events.dlq` — dead-letter destination reserved for failed consumer messages.
- `paylink.reconciliation-events` — reconciliation event stream reserved for the next evolution.

Payment events are sent only after the database transaction commits. The Notifications consumer group is `paylink-notifications`.
