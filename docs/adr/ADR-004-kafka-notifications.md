# ADR-004: Evolve payment notifications to Apache Kafka

- **Status:** Accepted
- **Date:** 2026-12-16
- **Decision owners:** PayLink engineering team

## Context

Payment processing currently publishes in-process Spring application events and the Notifications module consumes them in the same application. This couples notification delivery to the application process and does not provide a broker-backed boundary. Notification provider failures must never roll back a successful wallet/payment transaction.

## Decision

Publish `PaymentNotificationEvent` messages to the Kafka topic `paylink.payment-events`. `KafkaEventPublisher` registers a `TransactionSynchronizationManager` callback and sends only from `afterCommit`, so a transaction rollback does not emit a payment notification. The Notifications module consumes the topic with consumer group `paylink-notifications` and calls the existing notification service. The notification service continues to persist each channel delivery independently and retry failed channels without changing payment state.

Use a single-node Apache Kafka 3.9.0 KRaft broker for local development. Create `paylink.payment-events`, `paylink.payment-events.dlq`, and `paylink.reconciliation-events` at application startup. The reconciliation topic is provisioned for the next event-driven evolution; it is not consumed by this task.

`BillerResultReceived` remains an internal Spring application event because it is an integration callback used by Payment Processing, not a customer notification event.

## Alternatives considered

| Option | Advantages | Disadvantages |
|---|---|---|
| Keep Spring application events | Minimal code and infrastructure | In-process only; notification work shares application lifecycle |
| Kafka broker | Decouples producer and consumer; durable broker-backed queue; independent consumer group | Adds infrastructure, serialization and operational complexity |
| Direct HTTP call to a notification service | Simple request/response | Tight runtime coupling; notification outage can affect payment request latency |

## Consequences and trade-offs

- Notification delivery is asynchronous and independent of the payment transaction after commit.
- Kafka provides broker persistence, but the current implementation is not a transactional outbox: a process crash after DB commit and before Kafka send can still lose an event. A production deployment should add an outbox table and relay.
- Consumers should be idempotent because Kafka delivery is at-least-once. Notification records and payment references should be used to prevent duplicate customer messages in a future hardening step.
- The DLQ topic is provisioned for failed-consumer messages; retry and dead-letter policy should be tuned before production.
- A single broker is appropriate for local development only and is not highly available.
