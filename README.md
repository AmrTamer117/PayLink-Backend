# PayLink Backend

Bill-payment and digital wallet backend built with **Java 21**, **Spring Boot 4.2**, **PostgreSQL 16**, **Flyway**, **Apache Kafka 3.9.0 (KRaft)**, **Docker Compose**, and **GitHub Actions**.

PayLink lets customers top up a wallet and pay utility, water, and mobile-top-up bills through three heterogeneous mock billers (ElectroCo REST v2, AquaCo SOAP, TopUpNet async REST + HMAC webhooks). Money lives in an append-only ledger with exact `BigDecimal` / `NUMERIC(19,2)` arithmetic; payment notifications and settlement reconciliation run asynchronously over Kafka.

---

## Quick Start (2 Commands)

Prerequisite: **Docker Desktop** (or Docker Engine with Compose v2). Nothing else is needed for the backend stack (no local JDK, Maven, Node, or Postgres).

**1. Build and start the full stack** (`paylink-app`, PostgreSQL 16, Apache Kafka KRaft, and the 3 mock biller servers):

```bash
docker compose up -d --build
```

**2. Verify all services are healthy** (PayLink Actuator, ElectroCo, AquaCo, TopUpNet, Kafka; retries for up to ~90 s while the stack warms up):

```bash
./scripts/healthcheck.sh
```

*(No bash, e.g. Windows PowerShell: `curl.exe -f http://localhost:8080/actuator/health` returns `{"status":"UP"}` when the app is ready.)*

### Where things run

| What | URL / address |
| :--- | :--- |
| API base URL | `http://localhost:8080` |
| **Swagger UI** | `http://localhost:8080/swagger-ui.html` |
| OpenAPI 3.1 (live) | `http://localhost:8080/v3/api-docs.yaml` (exported and validated in [`docs/openapi.yaml`](docs/openapi.yaml)) |
| Health | `http://localhost:8080/actuator/health` |
| **Apache Kafka broker (KRaft)** | `localhost:29092` from the host, `kafka:9092` inside the Docker network |
| Mock ElectroCo / AquaCo / TopUpNet | `http://localhost:8081` / `:8082` / `:8083` (each exposes `/health`) |
| PostgreSQL 16 | `localhost:5432`, db `paylink`, user `paylink`, password `paylink` (local dev only) |

> **No Kafka web UI is bundled.** The broker is reachable at `localhost:29092`; to inspect topics without installing anything:
> ```bash
> docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
> ```
> Expected topics: `paylink.payment-events`, `paylink.payment-events.dlq`, `paylink.reconciliation-events`.

### Rollback

```bash
./scripts/rollback.sh
```

Re-tags the `:previous` backend image (`<compose-project>-app:previous`, tagged automatically by CI before each deploy) onto `:latest` and recreates only the `app` container with `--no-build`. **PostgreSQL and Kafka volumes are never touched.** If no `:previous` image exists the script exits with an error. Never run `docker compose down -v` as part of a rollback. Full manual procedure: [`docs/deployment.md`](docs/deployment.md).

### Optional: simple test UI

```bash
cd frontend && npm install && npm run dev
```

Open `http://localhost:5173` (proxied to `http://127.0.0.1:8080`).

---

## Seeded Demo Accounts

Created by Flyway [`V3__seed_data.sql`](src/main/resources/db/migration/V3__seed_data.sql). Login is by **phone number** (`POST /api/v1/auth/login` with `phoneNumber` + `password`). The passwords below were verified against the BCrypt hashes in `V3__seed_data.sql`. **Local/dev only. Change before any real deployment.**

| Role | Phone number (login) | Email | Password | Notes |
| :--- | :--- | :--- | :--- | :--- |
| `ADMIN` | `01000000001` | `admin@paylink.eg` | `Admin@PayLink2026!` | Catalog CRUD, promotions, reconciliation, support queries |
| `SUPPORT` | `01000000002` | `support@paylink.eg` | `Support@PayLink2026!` | Payment lookup, customer balance inspection, account block/unblock (FR-21), reconciliation review |
| `AGENT` | `01000000003` | `agent@paylink.eg` | `Agent@PayLink2026!` | Cash top-up deposits into customer wallets (shop `PayLink Downtown Kiosk`, terminal `TERM-EGY-0001`) |
| `CUSTOMER` | register via `POST /api/v1/auth/register` | n/a | user-chosen | Starts `BASIC` (5,000 EGP/day) with a 0.00 EGP wallet |

Try it:

```bash
curl -s -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"phoneNumber":"01000000001","password":"Admin@PayLink2026!"}'
```

---

## Architecture Snapshot

PayLink is a **layered modular monolith** (9 packages under `com.paylink.*`: `authentication`, `biller`, `common`, `fee`, `integration`, `notification`, `payment`, `reconciliation`, `wallet`) on one PostgreSQL 16 schema, evolved asynchronously through Apache Kafka.

| Metric | Value |
| :--- | :--- |
| REST endpoints | **30** in validated OpenAPI 3.1 ([`docs/openapi.yaml`](docs/openapi.yaml)) |
| Database | **20 tables** (Flyway `V1`-`V4`), **0 floating-point columns**, immutability triggers `LEDGER_IMMUTABLE` (`ledger_entry`) and `AUDIT_LOG_IMMUTABLE` (`audit_log`) |
| Automated tests | **435 passing** (0 failures, 0 errors, 0 skipped), all **8/8 Hard Cases** verified |
| Coverage (JaCoCo) | **95.72%** domain packages (2,549 / 2,663 lines), **95.12%** overall (3,062 / 3,219 lines); gate >= 70% |
| NFR-03 load test | 6,000 / 6,000 actual payments (99.87 payments/s, 12,000 HTTP reqs at 199.75 req/s), 0.00% errors, 0 dropped, HTTP p95 = 285.27 ms, p99 = 478.55 ms, 0.00 EGP ledger drift |

### Six design patterns

| # | Pattern | Module | Key classes |
| :-: | :--- | :--- | :--- |
| 1 | **Strategy** | `fee` | `FeeStrategy`, `FixedFeeStrategy`, `PercentageFeeStrategy`, `TieredFeeStrategy` |
| 2 | **Observer / event-driven** | `common`, `notification`, `payment` | `DomainEventPublisher`, `KafkaEventPublisher`, `SpringEventPublisher`, `NotificationKafkaListener`, `BillerResultEventListener` |
| 3 | **Adapter** | `integration` | `BillerAdapter`, `AbstractHttpBillerAdapter`, `ElectroCoAdapter` (REST v2 + HMAC + piasters), `AquaCoAdapter` (SOAP XML), `TopUpNetAdapter` (async REST + HMAC callback) |
| 4 | **Factory** | `integration` | `BillerAdapterFactory` |
| 5 | **State** | `payment` | `PaymentState`, `Initiated`, `FundsHeld`, `SentToBiller`, `Unknown`, `Failed`, `TerminalState` |
| 6 | **Command** | `payment` | `PaymentCommand`, `RetryUnknownPaymentCommand`, `UnknownPaymentRetryScheduler` |

### Event-driven evolution (Apache Kafka 3.9.0 KRaft)

- `paylink.payment-events` (group `paylink-notifications`): `KafkaEventPublisher` publishes `PaymentNotificationEvent` strictly inside `TransactionSynchronizationManager.afterCommit()`. `NotificationKafkaListener` persists bilingual (`EN`/`AR`) SMS and Push deliveries independently; failed deliveries retry at 30 s, 120 s, 600 s before settling as `UNDELIVERED`, never rolling back a committed payment.
- `paylink.payment-events.dlq`: dead-letter topic provisioned on startup (publishing/alerting policy is deferred to production hardening, see ADR-004).
- `paylink.reconciliation-events` (group `paylink-reconciliation`): `ReconciliationService` publishes `ReconciliationRequestedEvent` post-commit; `ReconciliationKafkaListener` resolves `UNKNOWN` payments and flags `STATUS_MISMATCH`, `AMOUNT_MISMATCH`, `MISSING_IN_PAYLINK` discrepancies for Support review without mutating wallet balances.

---

## Testing and Quality Gates

```bash
./mvnw checkstyle:check     # lint
./mvnw clean verify         # unit + integration + Hard Cases #1-#8 + JaCoCo >= 70% domain gate
```

Prerequisites for the Maven build: JDK 21 and a reachable PostgreSQL 16 (CI uses a `postgres:16-alpine` service on `localhost:5432`, db/user/password `paylink`). Integration tests use real PostgreSQL 16 and `@EmbeddedKafka`; **H2 is intentionally not used** because the migrations rely on `TIMESTAMPTZ`, `JSONB`, regex `CHECK` constraints, and PL/pgSQL triggers.

**Hard Cases #1-#8:** 100x concurrent idempotency, ElectroCo 12 s timeout (`UNKNOWN`), AquaCo SOAP refusal (`FAILED -> REFUNDED`), 100x concurrent wallet holds, SMS outage isolation over Kafka, 100x duplicate TopUpNet HMAC callbacks, settlement-mismatch reconciliation, and plug-and-play `GasCoAdapter` extension.

**NFR-03 load test** (k6, 100 payments/s x 60 s = 6,000 payments / 12,000 HTTP requests): reproduce with the commands in [`docs/performance-report.md`](docs/performance-report.md).

---

## Key Documentation (`docs/`)

| Topic | File |
| :--- | :--- |
| **Final report (<= 15 pages)** | [`docs/final-report.md`](docs/final-report.md) |
| Requirements | [`docs/requirements.md`](docs/requirements.md) |
| OpenAPI 3.1 contract / UI-to-API map | [`docs/openapi.yaml`](docs/openapi.yaml), [`docs/ui-api-mapping.md`](docs/ui-api-mapping.md) |
| UML diagrams (Mermaid) | [`docs/design/`](docs/design/) |
| ADRs | [`001` architecture style](docs/adr/001-architecture-style-and-evolution.md), [`002` module communication](docs/adr/002-module-communication.md), [`003` data ownership and immutable ledger](docs/adr/003-data-ownership-and-immutable-ledger.md), [`004` Kafka notifications](docs/adr/ADR-004-kafka-notifications.md) |
| Design-pattern critiques | [`docs/patterns/`](docs/patterns/) |
| Quality analysis | [`docs/quality-analysis.md`](docs/quality-analysis.md) |
| ElectroCo v2 change request | [`docs/electroco-v2-change-report.md`](docs/electroco-v2-change-report.md) |
| Performance / NFR-03 | [`docs/performance-report.md`](docs/performance-report.md) |
| Deploy, rollback, comparison | [`docs/deployment.md`](docs/deployment.md), [`docs/deployment-comparison.md`](docs/deployment-comparison.md) |
| AI prompt log | [`docs/prompt-log.md`](docs/prompt-log.md) |
