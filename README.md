# PayLink Backend

Bill-payment and digital wallet backend built with **Java 21**, **Spring Boot 4.2**, **PostgreSQL 16**, **Flyway**, **Apache Kafka 3.9.0 (KRaft)**, **Docker Compose**, and **GitHub Actions**.

---

## Quick Start (2 Commands)

Prerequisites: **Docker Desktop** (or Docker Engine with Compose v2).

1. **Build and start the full stack** (`paylink-app`, PostgreSQL 16, Apache Kafka KRaft, and all 3 mock biller servers):
   ```bash
   docker compose up -d --build
   ```

2. **Verify all services are healthy** (PayLink Actuator, Kafka broker, ElectroCo, AquaCo, and TopUpNet):
   ```bash
   ./scripts/healthcheck.sh
   ```
   *(Or on Windows PowerShell without bash: `curl.exe -f http://localhost:8080/actuator/health`)*

Once healthy:
- **API Base URL:** `http://localhost:8080`
- **Swagger UI:** `http://localhost:8080/swagger-ui.html`
- **OpenAPI 3.1 Spec:** `http://localhost:8080/v3/api-docs.yaml` (exported & validated in [docs/openapi.yaml](docs/openapi.yaml))
- **Apache Kafka Broker (KRaft):** `localhost:29092` (host) / `kafka:9092` (Docker network)
- **Mock Billers:** ElectroCo (`http://localhost:8081`), AquaCo (`http://localhost:8082`), TopUpNet (`http://localhost:8083`)
- **Rollback Command:** `./scripts/rollback.sh` (restores the `:previous` backend image without deleting database volumes; see [docs/deployment.md](docs/deployment.md))

### Optional: Start the Simple Test UI

```bash
cd frontend && npm install && npm run dev
```
Open `http://localhost:5173` (proxied to `http://127.0.0.1:8080`).

---

## Seeded Demo Accounts (Flyway `V3__seed_data.sql`)

| Role | Phone Number | Password | Notes |
| :--- | :--- | :--- | :--- |
| `ADMIN` | `01000000001` | `Admin@PayLink2026!` | Catalog CRUD, promotions, reconciliation, support queries |
| `SUPPORT` | `01000000002` | `Support@PayLink2026!` | Payment lookup, customer balance inspection, reconciliation review |
| `AGENT` | `01000000003` | `Agent@PayLink2026!` | Cash top-up deposits into customer wallets |
| `CUSTOMER` | Register via `POST /api/v1/auth/register` | User-chosen | Starts as `BASIC` (5,000 EGP/day) with 0.00 EGP wallet |

---

## Architecture & Implemented Scope

PayLink is a **layered modular monolith** (9 domain modules under `com.paylink.*`: `authentication`, `biller`, `common`, `fee`, `integration`, `notification`, `payment`, `reconciliation`, `wallet`) with **20 PostgreSQL 16 tables** (Flyway `V1`–`V4`), PostgreSQL `BEFORE UPDATE OR DELETE` immutability triggers (`LEDGER_IMMUTABLE`, `AUDIT_LOG_IMMUTABLE`), exact `BigDecimal` (`NUMERIC(19,2)`) accounting, and **6 design patterns**:

| Pattern | Module | Key Classes |
| :--- | :--- | :--- |
| **Strategy** | `fee` | `FeeStrategy`, `FixedFeeStrategy`, `PercentageFeeStrategy`, `TieredFeeStrategy` |
| **Observer / Event-Driven** | `common`, `notification`, `payment` | `DomainEventPublisher`, `KafkaEventPublisher`, `SpringEventPublisher`, `NotificationKafkaListener`, `BillerResultEventListener` |
| **Adapter** | `integration` | `BillerAdapter`, `AbstractHttpBillerAdapter`, `ElectroCoAdapter` (REST v2 + HMAC + piasters), `AquaCoAdapter` (SOAP XML), `TopUpNetAdapter` (Async REST + HMAC callback) |
| **Factory** | `integration` | `BillerAdapterFactory` |
| **State** | `payment` | `PaymentState`, `Initiated`, `FundsHeld`, `SentToBiller`, `Unknown`, `Failed`, `TerminalState` |
| **Command** | `payment` | `PaymentCommand`, `RetryUnknownPaymentCommand`, `UnknownPaymentRetryScheduler` |

### Event-Driven Evolution (Apache Kafka 3.9.0 KRaft)

Both **Notifications** and **Reconciliation** are decoupled from synchronous HTTP payment paths through Apache Kafka:

- `paylink.payment-events` (consumer group `paylink-notifications`): `KafkaEventPublisher` publishes `PaymentNotificationEvent` strictly inside `TransactionSynchronizationManager.afterCommit()`. `NotificationKafkaListener` persists bilingual (`EN`/`AR`) SMS and Push deliveries independently; failed deliveries retry 3 times (`30s`, `120s`, `600s`) before settling as `UNDELIVERED` without ever rolling back a committed payment.
- `paylink.payment-events.dlq`: Dead-letter topic provisioned on startup.
- `paylink.reconciliation-events` (consumer group `paylink-reconciliation`): `ReconciliationService` publishes `ReconciliationRequestedEvent` post-commit when a settlement file is submitted; `ReconciliationKafkaListener` resolves `UNKNOWN` payments and flags finalized-payment discrepancies (`STATUS_MISMATCH`, `AMOUNT_MISMATCH`, `MISSING_IN_PAYLINK`) for Support review without mutating wallet balances.

---

## Testing, Quality Gates & Benchmarks

```bash
# Checkstyle + full unit/integration/Hard Cases #1-#8 suite + JaCoCo >= 70% domain coverage gate
./mvnw checkstyle:check
./mvnw clean verify
```

> **Note:** Integration tests run against real PostgreSQL 16 (Testcontainers / local PostgreSQL) and `@EmbeddedKafka` because Flyway migrations use PostgreSQL-specific `TIMESTAMPTZ`, `JSONB`, regex `CHECK` constraints, and PL/pgSQL triggers. H2 is intentionally not used.

- **Hard Cases #1–#8:** Automated tests cover 100x concurrent idempotency, ElectroCo 12s timeout (`UNKNOWN`), AquaCo SOAP refusal (`FAILED -> REFUNDED`), 100x concurrent wallet holds, SMS outage isolation over Kafka, 100x duplicate TopUpNet HMAC callbacks, settlement mismatch reconciliation, and plug-and-play `GasCoAdapter` extension.
- **NFR-03 Load Test (100 req/s for 60s):** See [docs/performance-report.md](docs/performance-report.md) (`6,000/6,000` requests, `0.00%` errors, `0` dropped, `p95 = 30.01 ms`, `0.00 EGP` ledger drift).

---

## Key Documentation

- **OpenAPI 3.1 Contract:** [docs/openapi.yaml](docs/openapi.yaml)
- **UML Diagrams (Mermaid):** [docs/design/](docs/design/)
- **Architecture Decision Records:** [docs/adr/](docs/adr/) (`001`–`004`)
- **Design Pattern Critiques:** [docs/patterns/](docs/patterns/)
- **ElectroCo v2 Change Request Proof:** [docs/electroco-v2-change-report.md](docs/electroco-v2-change-report.md)
- **Quality & Deployment Docs:** [docs/quality-analysis.md](docs/quality-analysis.md), [docs/deployment.md](docs/deployment.md), [docs/deployment-comparison.md](docs/deployment-comparison.md)
- **AI Prompt Log:** [docs/prompt-log.md](docs/prompt-log.md)
