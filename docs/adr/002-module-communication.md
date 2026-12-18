# ADR-002: Inter-Module Communication Strategy

- **Status:** Accepted
- **Date:** 2026-12-17
- **Decision owners:** PayLink Engineering Team
- **Related ADRs:** [ADR-001: Architecture Style and Event-Driven Evolution](001-architecture-style-and-evolution.md), [ADR-004: Evolve payment notifications to Apache Kafka](ADR-004-kafka-notifications.md)

---

## Context

PayLink Backend is a single Spring Boot 4.2 (Java 21) application organized into nine vertical domain packages under `com.paylink.*` (`authentication`, `biller`, `common`, `fee`, `integration`, `notification`, `payment`, `reconciliation`, `wallet`) sharing one PostgreSQL 16 database (`paylink`, managed via Flyway migrations `V1`–`V4`) and a local single-node Apache Kafka 3.9.0 KRaft broker (`paylink-kafka`).

Across a single bill payment and its downstream lifecycle, multiple modules must collaborate under sharply different consistency and latency requirements:

1. **Synchronous financial orchestration (FR-8, FR-9, FR-10, FR-12, FR-18, NFR-01, NFR-02):** `payment` must validate catalog rules (`biller`), calculate exact `BigDecimal` fees and promotions (`fee`), enforce limits (`common`), lock and hold/capture/release wallet funds (`wallet`), and dispatch external biller requests (`integration`) while preserving ACID ledger integrity and avoiding long-held database locks during external HTTP/SOAP I/O.
2. **Asynchronous side effects isolated from payment latency and failures (FR-22, FR-23, FR-26, Hard Cases #5 & #7, NFR-05):** Bilingual (`EN`/`AR`) SMS/Push notifications (`notification`) and settlement file matching (`reconciliation`) must never block or roll back a committed payment, even if an SMS provider is down or a large settlement file is being reconciled.
3. **External asynchronous webhook callbacks (FR-14, Hard Case #6):** TopUpNet posts HMAC-signed results back to `integration` (`POST /api/v1/callbacks/topupnet`), which must deduplicate callbacks and trigger `payment` resolution (`Completed` or `Failed -> Refunded`) without introducing circular package dependencies between `integration` and `payment`.
4. **Throughput & team constraints (NFR-03):** The communication design must sustain 100 payments/sec (6,000 payments in 60s, 0 dropped) while staying debuggable and testable for a 4-developer team.

---

## Options Considered

| Quality / Dimension | Option 1: In-Process Service Interfaces + Apache Kafka for Async Events *(Selected)* | Option 2: Synchronous REST Between Services | Option 3: Shared Database Polling |
| :--- | :--- | :--- | :--- |
| **Consistency & Transactions** | **Strong where required.** Financial calls (`PaymentService` → `WalletService`, `AuditService`) share native PostgreSQL ACID transactions; async Kafka events publish strictly via `TransactionSynchronizationManager.afterCommit()`. | **Weak across boundaries.** Internal HTTP calls cannot participate in a single PostgreSQL transaction, requiring compensating calls/Sagas on partial failures. | **Eventual for polled workflows.** Local writes are ACID, but cross-module handoffs rely on polling tables and ad-hoc status flags (`PENDING`/`CLAIMED`) with lock-contention risk. |
| **Latency & Throughput (NFR-03)** | **Best.** Direct JVM method calls add near-zero overhead on the payment hot path; notification and reconciliation work runs off the request thread via Kafka consumers. | **Degraded.** Every payment incurs 4–5 extra internal HTTP round trips, JSON serialization/deserialization, and Tomcat thread consumption under 100 req/s load. | **Variable / Wasteful.** Either high poll frequency hammers PostgreSQL with continuous `SELECT` queries, or low poll frequency adds multi-second notification/reconciliation lag. |
| **Fault Isolation (Hard Cases #5 & #7)** | **High.** SMS outages or reconciliation spikes stay isolated behind Kafka consumer groups (`paylink-notifications`, `paylink-reconciliation`); committed payments never roll back. | **Poor.** Slow or failing `notification` or `reconciliation` endpoints stall caller threads and risk cascading timeouts unless extra circuit breakers and retries are built per link. | **Moderate.** Decouples request threads from consumers, but heavy polling queries compete directly with the financial ledger for PostgreSQL connections and I/O. |
| **Coupling & Evolvability** | **Low.** Modules depend on public service interfaces and immutable event records (`PaymentNotificationEvent`, `ReconciliationRequestedEvent`, `BillerResultReceived`), leaving a clean seam to extract `notification` or `reconciliation` later. | **Medium.** Requires internal URL routing, DTO versioning, service discovery, and internal auth/mTLS propagation even while all code lives in one team's repo. | **High (Schema Coupling).** Consumers must query another module's tables directly, breaking encapsulation and making schema migrations hazardous across teams. |
| **Operational & Testing Overhead** | **Moderate.** Adds one Kafka broker container (`apache/kafka:3.9.0` KRaft) and JSON serialization config; unit tests toggle `paylink.notifications.kafka.enabled=false` while integration tests use `@EmbeddedKafka`. | **High.** Requires separate runnable services or loopback HTTP overhead, internal retry/timeout tuning, and contract tests for every internal call. | **Low infrastructure, high DB tuning.** No broker to operate, but requires polling indexes, `SKIP LOCKED` claiming queries, stale-lease recovery, and cleanup jobs. |

### Explicit Trade-Off Summary by Option

- **Option 1 (In-Process Service Interfaces + Apache Kafka) — Trade-Offs:** Gains zero-hop JVM performance and native PostgreSQL ACID transactions for financial operations plus durable broker-backed decoupling for notifications and reconciliation. In exchange, the team must operate Kafka in Docker Compose, manage Jackson trusted-package/type configuration, accept at-least-once consumer delivery semantics, and recognize the post-commit window (non-transactional outbox gap) if the JVM crashes immediately after PostgreSQL commit before Kafka acknowledges.
- **Option 2 (Synchronous REST Between Services) — Trade-Offs:** Enforces hard process/network boundaries and independent deployment from Day 1, but pays immediate penalties in tail latency, serialization boilerplate, distributed failure modes (partial commits between `payment` and `wallet`), and cascading thread exhaustion whenever downstream notifications or reconciliation slow down.
- **Option 3 (Shared Database Polling) — Trade-Offs:** Avoids running a message broker altogether and keeps event persistence inside PostgreSQL ACID transactions, but tightly couples modules to each other's database tables, burns PostgreSQL connection pool and CPU cycles on continuous polling loops, introduces polling-interval latency, and requires hand-rolled claiming/locking logic to prevent duplicate processing.

---

## Decision

We adopt **Option 1: Synchronous In-Process Java Service Interfaces for transactional core workflows, combined with Apache Kafka (`apache/kafka:3.9.0` KRaft) for asynchronous customer notifications and settlement reconciliation**.

Below is the exact communication topology currently implemented in the repository.

### 1. Synchronous In-Process Service Interfaces (Same JVM)
Core request/response workflows communicate via injected Spring service beans rather than internal REST:

- **Payment orchestration (`com.paylink.payment`):**
  - `PaymentService` invokes `CatalogService` (active biller/service lookup and input validation), `FeeService` (fee and agent commission calculation), `WalletService` (`holdFunds`, `captureHold`, `releaseHold`, and linked ledger lookup for Support), `BillerGatewayService` (`inquire`, `pay`, `queryStatus`), and `ConfigurationService`.
  - `PaymentTransitionService` invokes `AuditService`.
  - `RetryUnknownPaymentCommand` and `UnknownPaymentRetryScheduler` invoke `PaymentService`, `CatalogService`, `BillerGatewayService`, and `ConfigurationService`.
- **Reconciliation (`com.paylink.reconciliation`):**
  - `ReconciliationService` invokes `CatalogService` (`getActiveBiller`), `BillerGatewayService` (`parseSettlementFile`), `PaymentService` (`findPaymentsForDate`, `resolveFromCallbackOrRecon`), and `AuditService`.
- **Authentication, Wallet, Catalog, Fee & Integration:**
  - `AuthServiceImpl` invokes `WalletService` (wallet provisioning on registration) and `AuditService`.
  - `WalletService`, `CatalogServiceImpl`, and `FeeServiceImpl` invoke `AuditService` and/or `ConfigurationService`.
  - `AbstractHttpBillerAdapter` subclasses (`ElectroCoAdapter`, `AquaCoAdapter`, `TopUpNetAdapter`) invoke `ConfigurationService` (`BILLER_TIMEOUT_SECONDS`).
- **Remaining direct cross-module repository reads (current codebase reality):**
  - Three classes still import a repository from another module directly rather than going through a service interface: `BillerGatewayService` (`integration` → `com.paylink.biller.repository.BillerRepository` to look up the `TOPUPNET` biller ID during webhook persistence), and `AuthServiceImpl` / `CustomUserDetailsService` (`authentication` → `com.paylink.wallet.repository.AccountRepository` for user registration and login lookup). These are localized read/auth lookups inside the same PostgreSQL database and are noted here honestly as tech debt to tighten behind service facades if modules are ever extracted.

### 2. Asynchronous Messaging via Apache Kafka
Kafka topics are provisioned on startup by `KafkaTopicConfiguration` (`src/main/java/com/paylink/common/kafka/KafkaTopicConfiguration.java`, 1 partition and 1 replica in local Compose) using topic constants from `KafkaTopics` (`src/main/java/com/paylink/common/kafka/KafkaTopics.java`):

| Kafka Topic | Producer (Post-Commit) | Partition Key & Payload | Consumer & Group ID |
| :--- | :--- | :--- | :--- |
| `paylink.payment-events` | `KafkaEventPublisher` (`@Primary`, registers `TransactionSynchronizationManager.afterCommit()`) | Key: `event.paymentRef()`<br>Payload: `PaymentNotificationEvent` (`PAYMENT_COMPLETED`, `PAYMENT_FAILED`, `PAYMENT_UNKNOWN`) | `NotificationKafkaListener`<br>`groupId = "paylink-notifications"` |
| `paylink.payment-events.dlq` | Provisioned by `KafkaTopicConfiguration` for failed notification consumer records *(dead-letter publishing/alerting policy deferred to production hardening per ADR-004)* | — | — |
| `paylink.reconciliation-events` | `ReconciliationService.submitSettlement(...)` (`TransactionSynchronizationManager.afterCommit()`) | Key: `String.valueOf(event.settlementFileId())`<br>Payload: `ReconciliationRequestedEvent` | `ReconciliationKafkaListener`<br>`groupId = "paylink-reconciliation"` |

In both producers (`KafkaEventPublisher` and `ReconciliationService`), `TransactionSynchronizationManager.afterCommit()` guarantees that rolled-back PostgreSQL transactions **never** publish events to Kafka, and runtime exceptions during post-commit `kafkaTemplate.send(...)` are caught and logged so a broker outage cannot undo a committed database transaction.

### 3. Where In-Process Spring Events Are Still Used
Two places in the codebase deliberately use Spring's in-process `ApplicationEventPublisher` rather than Apache Kafka:

1. **TopUpNet webhook callback resolution (`BillerResultReceived`):** When `BillerGatewayService.processTopUpNetCallback(...)` verifies an HMAC-signed callback and persists it as `PROCESSED`, it calls `domainEventPublisher.publish(BillerResultReceived)`. Even when Kafka is enabled, `KafkaEventPublisher.publish(BillerResultReceived)` explicitly delegates to `applicationEventPublisher.publishEvent(event)` — **not Kafka**. `BillerResultEventListener` (`src/main/java/com/paylink/payment/service/BillerResultEventListener.java`, `@EventListener`) receives the event synchronously in-process and calls `PaymentService.resolveFromCallbackOrRecon(...)`. This avoids a circular dependency (`integration` does not import `payment`) while keeping webhook deduplication and payment capture/release tightly coordinated inside the monolith.
2. **Test / non-Kafka fallback (`SpringEventPublisher`):** When `paylink.notifications.kafka.enabled=false` (configured for standard unit/non-Kafka tests), `SpringEventPublisher` (`src/main/java/com/paylink/common/event/SpringEventPublisher.java`) publishes `PaymentCompletedEvent`, `PaymentFailedEvent`, and `PaymentUnknownEvent` in-process to `NotificationService`'s `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)` handlers.

### 4. External HTTP/SOAP vs. Internal Modules & Module-Local Polling
- **Zero internal REST:** No PayLink module makes HTTP/REST calls to another PayLink module. `java.net.http.HttpClient` is used exclusively inside `com.paylink.integration.adapter.*` for outbound calls to external biller endpoints (`mock-electroco:8081`, `mock-aquaco:8082`, `mock-topupnet:8083`), and `CallbackController` (`POST /api/v1/callbacks/topupnet`) receives external webhooks from TopUpNet.
- **Zero cross-module DB polling:** Modules do not poll each other's database tables. The only `@Scheduled` database pollers in the codebase operate strictly over their **own module's tables**:
  - `NotificationService.retryFailedDeliveries()` (`@Scheduled(fixedDelayString = "${paylink.notification.retry-poll-ms:5000}")`) polls `notification` rows due for SMS/Push retry (`30s`, `120s`, `600s` → `UNDELIVERED`).
  - `UnknownPaymentRetryScheduler.retryDueUnknownPayments()` (`@Scheduled(fixedDelayString = "${paylink.payment.unknown-retry-poll-ms:15000}")`) polls `payment` rows in `UNKNOWN` status due for status re-query (`+1m`, `+5m`, `+15m`).

---

## Consequences and Trade-Offs

### Positive Consequences
- **ACID Integrity on the Financial Path:** Wallet holds, captures, releases, ledger entries, payment transitions, and audit logs commit atomically in PostgreSQL without distributed Saga complexity or internal HTTP failure modes.
- **Non-Blocking Async Boundaries:** Customer notifications (`paylink.payment-events`) and settlement matching (`paylink.reconciliation-events`) run asynchronously behind dedicated Kafka consumer groups, preventing SMS outages or heavy settlement batches from stalling payment requests.
- **Clean Decoupling of Webhooks Without Circular Imports:** `BillerResultReceived` breaks the compile-time cycle between `integration` and `payment` while keeping callback state resolution synchronous and deterministic.
- **Low-Friction Testing:** Disabling Kafka (`paylink.notifications.kafka.enabled=false`) keeps unit suites fast while `@EmbeddedKafka` integration tests (`HardCase5NotificationKafkaIntegrationTest`, `HardCase7ReconciliationTest`) verify real Kafka serialization and listener behavior.

### Negative Consequences & Known Risks (Mitigations)
- **Post-Commit Crash Window (No Transactional Outbox Yet):** `TransactionSynchronizationManager.afterCommit()` prevents phantom events on rollback, but a JVM crash between PostgreSQL commit and `kafkaTemplate.send(...)` acknowledgment can drop an event. *Mitigation:* Introduce a persisted outbox table with a relay/CDC publisher before production rollout.
- **At-Least-Once Kafka Delivery:** Consumer retries or broker restarts can deliver a message more than once. *Mitigation:* `ReconciliationService.processReconciliation(...)` is idempotent (guards `UNKNOWN` transitions and checks `existsByReportIdAndPaymentReferenceAndDiscrepancyType(...)`); `NotificationService` should add a uniqueness guard on `(paymentRef, channel, messageType)` in production.
- **Unwired DLQ Handler & Single-Node Broker:** `paylink.payment-events.dlq` is created by `KafkaTopicConfiguration`, and the local Compose broker runs single-node KRaft (`partitions = 1`, `replicas = 1`). Production requires configuring Spring Kafka's `DeadLetterPublishingRecoverer`, consumer lag monitoring, and a multi-broker cluster.
- **Three Direct Cross-Module Repository Imports:** `BillerGatewayService` (`BillerRepository`) and `authentication` (`AccountRepository`) read tables owned by `biller` and `wallet`; extracting those modules into separate services later requires replacing those three repository calls with service/API contracts.

---

## Key Repository References

| Communication Mechanism | Implementation Files |
| :--- | :--- |
| Kafka Topics & Auto-Creation | `src/main/java/com/paylink/common/kafka/KafkaTopics.java`, `src/main/java/com/paylink/common/kafka/KafkaTopicConfiguration.java` |
| Event Contracts & Publishers | `src/main/java/com/paylink/common/event/DomainEventPublisher.java`, `KafkaEventPublisher.java`, `SpringEventPublisher.java`, `PaymentNotificationEvent.java`, `BillerResultReceived.java` |
| Kafka Consumers | `src/main/java/com/paylink/notification/messaging/NotificationKafkaListener.java`, `src/main/java/com/paylink/reconciliation/listener/ReconciliationKafkaListener.java` |
| In-Process Callback Event Bridge | `src/main/java/com/paylink/integration/service/BillerGatewayService.java`, `src/main/java/com/paylink/payment/service/BillerResultEventListener.java` |
| Reconciliation Kafka Producer | `src/main/java/com/paylink/reconciliation/service/ReconciliationService.java`, `src/main/java/com/paylink/reconciliation/event/ReconciliationRequestedEvent.java` |
| Module-Local Retry Schedulers | `src/main/java/com/paylink/notification/service/NotificationService.java`, `src/main/java/com/paylink/payment/scheduler/UnknownPaymentRetryScheduler.java` |
| Broker & Property Configuration | `docker-compose.yml`, `src/main/resources/application.properties` |
