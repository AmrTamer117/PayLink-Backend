# ADR-001: Architecture Style and Event-Driven Evolution

- **Status:** Accepted
- **Date:** 2026-12-17
- **Decision owners:** PayLink Engineering Team
- **Related ADRs:** [ADR-004: Evolve payment notifications to Apache Kafka](ADR-004-kafka-notifications.md)

---

## Context

PayLink is an electronic bill-payment and digital wallet backend built with Spring Boot 4.2 (Java 21) and PostgreSQL 16 by a 4-person engineering team under a tight Phase 2 delivery schedule. The architecture must satisfy strict financial, integration, and operational requirements simultaneously:

1. **Financial Consistency & Immutable Ledger (NFR-01, NFR-02, Hard Case #4):** Wallet balances are computed strictly as `SUM(ledger_entry)` with exact `BigDecimal` arithmetic (`NUMERIC(19,2)`), PostgreSQL `BEFORE UPDATE OR DELETE` immutability triggers (`V2__immutability_triggers.sql`), and pessimistic row locking (`SELECT ... FOR UPDATE`) on `wallet` during holds, captures, and releases so concurrent payments can never drive a balance negative.
2. **Heterogeneous External Billers & Fault Isolation (FR-14, FR-15, NFR-04, NFR-05, Hard Cases #2, #3, #6, #8):** PayLink integrates with three distinct biller protocols — ElectroCo (sync REST/JSON), AquaCo (sync SOAP XML), and TopUpNet (async REST/JSON with HMAC-SHA256 webhook callbacks) — enforcing a 10-second timeout (`BILLER_TIMEOUT_SECONDS`) and isolating slow or failing billers from healthy ones.
3. **Non-Blocking Customer Notifications (FR-22, FR-23, Hard Case #5):** Payment outcomes (`COMPLETED`, `FAILED`, `UNKNOWN`) trigger bilingual (`EN`/`AR`) SMS and Push receipts. An SMS/Push provider outage must **never** block or roll back a committed payment, and failed deliveries must retry progressively (`30s`, `120s`, `600s` via `ConfigurationService`) before settling as `UNDELIVERED`.
4. **Asynchronous Daily Reconciliation (FR-26, Hard Case #7):** Settlement files (CSV/XML/JSON) must be ingested, validated (malformed files rejected as `FAILED` with zero mutations), and reconciled asynchronously against PayLink payments without blocking HTTP request threads or mutating wallet balances on status/amount discrepancies.
5. **Throughput & Delivery Constraints (NFR-03):** The backend must sustain 100 payments/sec for 60 seconds (6,000 payments, 0 dropped) while keeping local Docker Compose setup, CI/CD pipelines, and cross-team collaboration manageable for 4 developers.

---

## Options Considered

| Quality / Dimension | Option 1: Layered Modular Monolith Evolved via Apache Kafka *(Selected)* | Option 2: Big-Bang Microservices (from Day 1) | Option 3: Pure Synchronous Monolith (No Broker) |
| :--- | :--- | :--- | :--- |
| **Consistency & ACID** | **Strong.** Single PostgreSQL database allows native ACID transactions spanning wallet holds, ledger entries, payment state transitions, and audit logs. | **Weak / Complex.** Requires distributed Sagas, compensating transactions, and two-phase or eventual consistency across Wallet, Payment, and Audit databases. | **Strong** for DB writes, but **dangerous** when external SMS/Push calls execute inside `@Transactional` blocks (risking unintended rollbacks). |
| **Fault Isolation (Hard Case #5, NFR-05)** | **High.** Financial core commits first; notification & reconciliation workloads run asynchronously behind Kafka consumer groups with independent retries and DLQ. | **High** at process level, but network hops and partial outages between internal services introduce new failure modes on every payment. | **Poor.** An SMS gateway timeout or heavy nightly settlement reconciliation directly stalls Tomcat request threads and can roll back or time out payments. |
| **Operational Complexity** | **Moderate.** One Spring Boot deployable (`paylink-app`), PostgreSQL 16, single-node Kafka 3.9.0 KRaft, and 3 mock billers in `docker-compose.yml`. Single CI build & health check. | **Very High.** 6–8 independent builds, Docker images, service discovery/API gateway, distributed tracing, contract versioning, and multi-DB migrations. | **Low.** Only the app container and PostgreSQL are required. |
| **Performance & Throughput (NFR-03)** | **High.** Zero network serialization overhead between `PaymentService`, `CatalogService`, `FeeService`, and `WalletService`; offloads notification & reconciliation I/O off the payment critical path. | **Medium.** Extra HTTP/gRPC hops per inquiry and payment (`Payment → Catalog → Fee → Wallet → Integration`) add tail latency and serialization cost under 100 req/s. | **Degraded under load.** Payment request latency directly includes SMS/Push provider latency and reconciliation CPU/DB spikes. |
| **Team Velocity (4 Developers)** | **High.** Clear package boundaries (`authentication`, `biller`, `common`, `fee`, `integration`, `notification`, `payment`, `reconciliation`, `wallet`) let 4 developers work in parallel branches with low friction. | **Low.** High boilerplate overhead (clients, auth propagation, CI matrices, cross-repo coordination) slows feature delivery and Hard Case testing. | **High initially**, but breaks down as Hard Cases #5 and #7 require ad-hoc thread pools and non-durable in-memory queues. |
| **Modifiability & Future Extraction** | **High.** Modules communicate strictly via public service interfaces and immutable event DTOs (`PaymentNotificationEvent`, `ReconciliationRequestedEvent`), allowing `notification` or `reconciliation` to be extracted into standalone microservices later without rewriting `payment`. | **High** per service once running, but premature boundaries are expensive to refactor when domain contracts evolve. | **Low.** Synchronous coupling between payment orchestration, notifications, and reconciliation makes future extraction invasive. |

---

## Decision

We adopt **Option 1: Layered Modular Monolith with strict module boundaries, evolved asynchronously via Apache Kafka (`apache/kafka:3.9.0` KRaft)**.

### 1. Modular Monolith Core & Strict Package Boundaries
The application is organized as cohesive vertical domain packages under `com.paylink.*` (`authentication`, `biller`, `common`, `fee`, `integration`, `notification`, `payment`, `reconciliation`, `wallet`).
- **Public Service Contracts Only:** Cross-module orchestration goes strictly through public service interfaces — e.g., `PaymentService` invokes `CatalogService`, `FeeService`, `WalletService`, `BillerGatewayService`, and `ConfigurationService`, and `ReconciliationService` invokes `CatalogService`, `BillerGatewayService`, `PaymentService`, and `AuditService` without injecting foreign module repositories.
- **ACID Financial Transactions:** Wallet holds, captures, releases, ledger appends, payment state transitions, and audit logs execute inside local PostgreSQL ACID transactions with pessimistic locking (`WalletService`), while external biller HTTP/SOAP I/O is dispatched outside wallet lock windows (`PaymentService`).

### 2. Two-Step Event-Driven Evolution Path
Rather than building distributed infrastructure upfront or staying permanently synchronous, we evolved asynchronous subsystems in two clean steps behind the `DomainEventPublisher` abstraction (`src/main/java/com/paylink/common/event/DomainEventPublisher.java`):

- **Step 1 — In-Process Spring Domain Events (Commits `0efc1cd`, `fabeec2`):**
  - `PaymentService` emitted immutable event records (`PaymentCompletedEvent`, `PaymentFailedEvent`, `PaymentUnknownEvent`) through `DomainEventPublisher` backed by `SpringEventPublisher` (`ApplicationEventPublisher`).
  - `NotificationService` observed those events via `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)` in an isolated `@Transactional(propagation = Propagation.REQUIRES_NEW)` boundary so SMS/Push failures never affected committed payments.
- **Step 2 — Apache Kafka Event-Driven Broker (Commits `0aa9cac`, `6dfbf76`, `c1de3a0`, `389f88c`):**
  - **Broker Technology Note:** Earlier Phase 2 draft plans considered RabbitMQ; during implementation the team standardized on **Apache Kafka 3.9.0 (KRaft mode)** (`spring-boot-starter-kafka`, `docker-compose.yml` service `paylink-kafka`), documented in [ADR-004](ADR-004-kafka-notifications.md), to gain durable partitioned event logs, replayability, and independent consumer groups without ZooKeeper overhead.
  - **Post-Commit Publishing:** `KafkaEventPublisher` (`@Primary`, enabled via `paylink.notifications.kafka.enabled=true`) translates domain events into `PaymentNotificationEvent` and registers a `TransactionSynchronizationManager` `afterCommit()` hook before sending to `paylink.payment-events`. Rolled-back database transactions therefore **never** emit phantom Kafka messages, and a Kafka outage after commit is caught and logged without undoing the payment.
  - **Independent Consumer Groups & Topics** (`src/main/java/com/paylink/common/kafka/KafkaTopics.java` and `KafkaTopicConfiguration.java`):
    - `paylink.payment-events` (plus `paylink.payment-events.dlq`) → consumed by `NotificationKafkaListener` (`groupId = "paylink-notifications"`), delegating to `NotificationService` with per-channel error isolation (`SMS`, `PUSH`) and `@Scheduled` retries (`30s`, `120s`, `600s` → `UNDELIVERED`).
    - `paylink.reconciliation-events` → published post-commit by `ReconciliationService.submitSettlement(...)` and consumed by `ReconciliationKafkaListener` (`groupId = "paylink-reconciliation"`), isolating nightly settlement matching and Hard Case #7 discrepancy flagging from the HTTP submission thread.
  - **Internal Callbacks Remain Synchronous:** `BillerResultReceived` (emitted by `BillerGatewayService` on verified TopUpNet HMAC webhooks) stays on Spring's `ApplicationEventPublisher` (`BillerResultEventListener`), because callback deduplication and payment capture/release are internal domain state transitions inside the monolith rather than external customer notifications.
  - **Test Isolation:** Unit and non-Kafka integration tests toggle `paylink.notifications.kafka.enabled=false` via Maven Surefire (`pom.xml`), activating `SpringEventPublisher` without requiring a live broker, while `HardCase5NotificationKafkaIntegrationTest` and `HardCase7ReconciliationTest` verify end-to-end Kafka behavior against `@EmbeddedKafka`.

---

## Consequences and Trade-Offs

### Positive Consequences
- **Zero Distributed-Transaction Complexity:** Atomic ledger integrity (`WalletService` + PostgreSQL immutability triggers + pessimistic locks) is guaranteed natively by PostgreSQL ACID transactions.
- **Proven Fault Isolation (Hard Cases #5 & #7):** An SMS provider outage or reconciliation backlog cannot block, fail, or roll back bill payments; Kafka buffers events durably while `NotificationService` retries independently.
- **High Developer Productivity & Clean Extraction Seam:** All 4 developers shipped 9 cohesive modules and 424 automated tests in a single repository with one CI pipeline (`.github/workflows/ci.yml`). Because `notification` and `reconciliation` already communicate exclusively via Kafka event DTOs (`PaymentNotificationEvent`, `ReconciliationRequestedEvent`) and public interfaces, either module can be extracted into an independent microservice later with minimal code changes.

### Negative Consequences & Known Risks (Mitigations)
- **Non-Transactional Outbox Gap:** Using `TransactionSynchronizationManager.afterCommit()` prevents publishing rolled-back transactions, but a JVM crash in the narrow window *after* PostgreSQL commit and *before* `kafkaTemplate.send(...)` acknowledges can drop an event. *Mitigation for production:* introduce a persisted transactional outbox table with a polling/CDC relay (also noted in [ADR-004](ADR-004-kafka-notifications.md)).
- **At-Least-Once Consumer Semantics:** Kafka redelivery can replay a message. *Mitigation:* `ReconciliationService.processReconciliation(...)` is idempotent (guarding `UNKNOWN` transitions and checking `existsByReportIdAndPaymentReferenceAndDiscrepancyType(...)` before creating `ReconciliationItem`s); production hardening should likewise add idempotency deduplication on `(paymentRef, channel, messageType)` in `NotificationService`.
- **Single-Node Broker in Local Compose:** The single-node KRaft container (`replication-factor = 1`, `partitions = 1`) is appropriate for local development and CI verification only; production deployment requires a multi-broker Kafka cluster with replication factor `>= 3`, DLQ alerting, and consumer lag monitoring.

---

## Key Repository References

| Responsibility | Implementation Files |
| :--- | :--- |
| Domain Event Contract & Publishers | `src/main/java/com/paylink/common/event/DomainEventPublisher.java`, `SpringEventPublisher.java`, `KafkaEventPublisher.java`, `PaymentNotificationEvent.java` |
| Kafka Topics & Broker Config | `src/main/java/com/paylink/common/kafka/KafkaTopics.java`, `KafkaTopicConfiguration.java`, `docker-compose.yml`, `src/main/resources/application.properties` |
| Notification Consumer & Retry Service | `src/main/java/com/paylink/notification/messaging/NotificationKafkaListener.java`, `src/main/java/com/paylink/notification/service/NotificationService.java` |
| Reconciliation Producer & Consumer | `src/main/java/com/paylink/reconciliation/service/ReconciliationService.java`, `src/main/java/com/paylink/reconciliation/listener/ReconciliationKafkaListener.java` |
| Synchronous Core Services | `src/main/java/com/paylink/payment/service/PaymentService.java`, `src/main/java/com/paylink/wallet/service/WalletService.java`, `src/main/java/com/paylink/fee/service/FeeServiceImpl.java`, `src/main/java/com/paylink/biller/service/impl/CatalogServiceImpl.java`, `src/main/java/com/paylink/integration/service/BillerGatewayService.java` |
| End-to-End Kafka Proof Tests | `src/test/java/com/paylink/notification/HardCase5NotificationKafkaIntegrationTest.java`, `src/test/java/com/paylink/reconciliation/HardCase7ReconciliationTest.java`, `src/test/java/com/paylink/common/event/KafkaEventPublisherTest.java` |
