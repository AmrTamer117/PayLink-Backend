<!--
PAGE BUDGET (A4, 10 pt body, 20 mm margins, tables ~8.5 pt)  -- hard limit: <= 15 pages
 Section                                              Cap (pp)  Draft-render (pp, see note)
 Cover + executive summary + verified metrics            1        1
 1. Team + Phase 1 -> Phase 2 role rotation              1        1
 2.1 Architecture overview + DB/API snapshot             1
 2.2 ADR-001 / ADR-002 / ADR-003 (condensed)             2        1 (2.1 + 2.2 together)
 2.3 Quality analysis (one page)                         1        1
 2.4 Kafka evolution diagram + sequence                  1        1
 3. Six-pattern catalogue + folder + module map          2        1
 4. ElectroCo v2 change request + git diff --stat        1        1
 5. Test results (hard cases, coverage, TDD, NFR-03)     2        1
 6. CI/CD + deploy/rollback + deployment comparison      2        1
 7. AI lessons learned (new)                             1        1
 Reserve (overflow only; none left after section 7)      0
 TOTAL CAP                                              15        10
 Note: the draft render (pandoc -> HTML -> wkhtmltopdf, Mermaid shown as code, ~8.4 pt effective text)
 produced 9 pages with one page per section (10 with section 7). Scaling to a true 10 pt body and real diagrams gives an
 estimated 12-14 pages (with section 7). Confirm after export:  pdfinfo docs/final-report.pdf | grep Pages   (must be <= 15)
 Export: pandoc docs/final-report.md -f gfm -t html5 -s -c print.css -o r.html &&
         wkhtmltopdf --enable-local-file-access --disable-smart-shrinking -s A4 -T 20mm -B 20mm -L 20mm -R 20mm r.html docs/final-report.pdf
 (Mermaid blocks render natively on GitHub; for the PDF export pre-render them with `mmdc`.
  Each <div class="pagebreak"> forces a new page.)
-->

# PayLink Backend: Final Report

**Course deliverable:** GitHub Issue #35 (`[Docs] Final Report (<=15 Pages), 2-Command README & Role Rotation`), branch `docs/p4-final-report`, wave W5
**Repository:** `PayLink-Backend` (Java 21, Spring Boot 4.2, PostgreSQL 16, Apache Kafka 3.9.0 KRaft)
**Date:** 2026-12-18

## Executive summary

PayLink is a bill-payment and digital-wallet backend. Customers top up a wallet (card, or cash through an Agent) and pay electricity, water, and mobile top-up bills through three mock billers that deliberately speak incompatible protocols: **ElectroCo** (REST/JSON, migrated to API v2 with HMAC-SHA256 and integer piasters), **AquaCo** (SOAP/XML), and **TopUpNet** (asynchronous REST with HMAC-signed webhooks). The system is a layered modular monolith on a single PostgreSQL schema, with an append-only ledger enforced by database triggers, and with notifications and reconciliation evolved onto Apache Kafka. A stranger can run the full stack from a clean clone with two commands (`docker compose up -d --build`, then `./scripts/healthcheck.sh`); see the root `README.md`.

| Verified metric | Result |
| :--- | :--- |
| Automated tests | **424 passing**, 0 failures, 0 errors, 0 skipped; all **8/8 Hard Cases** verified |
| JaCoCo line coverage (gate >= 70%) | **95.54%** domain packages (2,526 / 2,644), **94.82%** overall (3,001 / 3,165) |
| REST API | **28** endpoints in validated OpenAPI 3.1 (`docs/openapi.yaml`, 0 Redocly errors) |
| Database | **20** PostgreSQL 16 tables (Flyway `V1`-`V4`), **0** floating-point columns, **2** immutability triggers (`LEDGER_IMMUTABLE`, `AUDIT_LOG_IMMUTABLE`) |
| AI prompt log | **13** entries (5 Phase 1 + 8 Phase 2); **9** Rejected/Fixed (3 + 6), **4** Accepted |
| NFR-03 load test | **6,000 / 6,000 actual payments** (99.87 payments/s, 12,000 HTTP reqs at 199.75 req/s), 0.00% errors, 0 dropped, HTTP p95 = 285.27 ms, p99 = 478.55 ms, **0.00 EGP** ledger drift |

<div class="pagebreak"></div>

## 1. Team and Phase 1 -> Phase 2 role rotation

| GitHub handle | Phase 1 role | Phase 2 role | Key ownership evidence |
| :--- | :--- | :--- | :--- |
| `@AmrTamer117` | **Quality/DevOps Lead** | **Architecture Lead** | P1: bootstrapped Spring Boot, Docker Compose, Checkstyle, and GitHub Actions CI (`95c7eb7`), assembled Phase 1 ER/Class diagrams & report merges. P2: led Kafka notification evolution (`0aa9cac`, Prompt #9), Strategy fee TDD (`ff090bd`->`deced64`->`41bce92`), ElectroCo v2 isolation, ADR-003, Quality Analysis, and Final Report. |
| `@OmarMustafaDev` | **Architecture Lead** | **Quality/DevOps Lead** | P1: authored all 4 behavioral UML diagrams (`2f392fb`: use-case, state, pay-a-bill & refund sequences; PR #2) and Prompts #1/#2/#5. P2: built CI/CD deploy + rollback + JaCoCo >= 70% gate (`b4f0988`..`7506af3`), Flyway V1–V3 + immutability & Hard Cases #1/#4/#7, 3 mock billers, NFR-03 k6 benchmark, and OpenAPI 3.1 contract validation. |
| `@Amr-khaled11` | **Requirements/Product Lead** | **Integration & Core API Lead** | P1: refined `docs/requirements.md` and `docs/Report.pdf` (`ad07da8`, PR #3) and authored US-10 idempotency story (Prompt #3). P2: led Biller Adapters + Factory + TopUpNet HMAC callbacks (`6a08638`..`284feda`), Payment Orchestration + FR-18 limits, Wallet APIs, Hard Cases #2/#3/#6/#8 & NFR-05 isolation, >90% domain coverage suites, and ADR-001/002 + pattern critiques. |
| `@Blobox8` | **Backend & Domain Modeling Lead** | **Requirements/Product Lead** | P1: early backend domain prototypes & requirements/module validation (`d5ec60d`, `842fd38`, `f2f9119`). P2: enforced Section 2.5 Payment State Machine TDD (`85aa4d5`->`e6b9510`->`e279841`), State/Command pattern critiques, initial NFR-03 k6 load script (`ca8ae38`), Deployment Comparison, and Phase 1/2 AI Prompt Log completion (`b256999`). |

All three mandatory leadership tracks (**Requirements/Product Lead**, **Quality/DevOps Lead**, and **Architecture Lead**) are covered in both phases, and every member rotated to a different role between Phase 1 and Phase 2.

**Contribution evidence reconciled across Git identities** (`git log --all` + `docs/prompt-log.md`; 4 team members mapped from 5 local Git author names):

| Team member (Git author identities) | Visible repository work | Prompt-log entries |
| :--- | :--- | :--- |
| `@AmrTamer117` (`AmrTamer117`, `Amr Tamer`) | Phase 1 bootstrap/CI/ER & Class diagrams; Phase 2 JWT/auth setup, Biller Catalog, Fee Strategy TDD, Kafka notifications, ElectroCo v2 migration, ADR-003, Quality Analysis, README & Final Report | #4 (P1), #9 (P2) |
| `@OmarMustafaDev` (`Omar Wael`, `Omar Mustafa`) | Phase 1 UML sequence/state/use-case diagrams; Phase 2 Flyway V1–V3, Wallet Ledger TDD, Hard Cases #1/#4/#7, 3 Dockerized mock billers, Notifications, Kafka Reconciliation, CI/CD + JaCoCo gate + deploy/rollback, NFR-03 k6 benchmark, OpenAPI 3.1, UML alignment, PR merges | #1, #2, #5 (P1), #10–#13 (P2) |
| `@Amr-khaled11` (`amr khaled`, `Amr Khaled`) | Phase 1 requirements & report updates; Phase 2 Exceptions/Config TDD, Wallet endpoints TDD, Biller Adapters/Factory/Callbacks TDD, Payment Orchestration + FR-18 limits TDD, Hard Cases #2/#3/#6/#8 & NFR-05, >90% domain-coverage suites, ADR-001/002, Strategy/Observer/Adapter/Factory critiques & ElectroCo v2 report | #3 (P1), #6, #7, #8 (P2) |
| `@Blobox8` (`Blobox8`, `Albaraa`) | Early module prototypes; Phase 2 Payment State Machine TDD (concrete State pattern), State/Command critiques, `load-test/paylink-load.js`, Deployment Comparison, Prompt Log completion | Prompt-log audit commit (`b256999`) |


<div class="pagebreak"></div>

## 2. Architecture

### 2.1 Overview and DB/API snapshot

PayLink is a **layered modular monolith** of nine vertical packages under `com.paylink.*`: `authentication`, `biller`, `common`, `fee`, `integration`, `notification`, `payment`, `reconciliation`, `wallet`. A bill payment runs in three short phases so that no DB lock or connection is held during the biller call.

```mermaid
flowchart LR
  C[Customer / Agent / Support / Admin] -->|JWT, REST /api/v1| API[Spring Boot app :8080]
  API --> PAY[payment]
  PAY --> CAT[biller catalogue] & FEE[fee strategies] & WAL[wallet ledger]
  PAY --> INT[integration: adapters + factory]
  INT --> E[ElectroCo :8081] & A[AquaCo :8082] & T[TopUpNet :8083]
  T -. HMAC webhook .-> INT
  WAL & PAY & CAT --> PG[(PostgreSQL 16)]
  PAY -- afterCommit --> K[(Kafka 3.9.0 KRaft :29092)]
  K --> NOT[notification: SMS / Push, EN/AR]
  K --> REC[reconciliation]
```

| Snapshot | Value | Source |
| :--- | :--- | :--- |
| REST endpoints | **28** (27 paths), OpenAPI **3.1.0**, 0 Redocly errors | `docs/openapi.yaml` |
| Tables | **20** (`V1__init.sql`), migrations `V1`-`V4` | `src/main/resources/db/migration/` |
| Money columns | `NUMERIC(19,2)`; **0** floating-point columns | `V1__init.sql` |
| Immutability triggers | `trg_ledger_entry_immutable` -> `LEDGER_IMMUTABLE`; `trg_audit_log_immutable` -> `AUDIT_LOG_IMMUTABLE` (reject `UPDATE`/`DELETE`) | `V2__immutability_triggers.sql` |
| Runtime topology | `app`, `db` (postgres:16-alpine), `kafka` (apache/kafka:3.9.0), 3 mock billers | `docker-compose.yml` |
| Design diagrams | use case, domain class, ER, payment state, pay-a-bill sequence, refund sequence, Kafka flow | `docs/design/*.mmd` |

### 2.2 Architecture Decision Records (condensed)

**ADR-001: Layered modular monolith evolved via Apache Kafka** (`docs/adr/001-architecture-style-and-evolution.md`; Accepted 2026-12-17)
*Context:* strict financial consistency (NFR-01/02), three incompatible billers with a 10 s timeout, notifications that must never roll back a payment (Hard Case #5), asynchronous reconciliation (Hard Case #7), 100 payments/s (NFR-03), a four-person team.
*Options:* (1) modular monolith + Kafka; (2) microservices from day one; (3) purely synchronous monolith.
*Decision:* option 1. Cross-module calls use public service interfaces; ACID transactions stay local to PostgreSQL; evolution happens in two steps behind `DomainEventPublisher` (in-process Spring events, then Kafka). An earlier draft considered RabbitMQ; the team standardised on Kafka KRaft (ADR-004).
*Consequences:* no distributed transactions and a clean extraction seam for `notification` and `reconciliation`. Known risks: no transactional outbox (a crash between commit and send can drop an event), at-least-once consumers, single-node broker (local only).

**ADR-002: Inter-module communication** (`docs/adr/002-module-communication.md`; Accepted 2026-12-17)
*Context:* synchronous financial orchestration vs asynchronous side effects vs an inbound TopUpNet webhook, without circular `integration` <-> `payment` dependencies.
*Options:* (1) in-process service interfaces + Kafka; (2) synchronous REST between modules; (3) shared-database polling.
*Decision:* option 1. `PaymentService` calls `CatalogService`, `FeeService`, `WalletService`, `BillerGatewayService`, `ConfigurationService` directly. Topics: `paylink.payment-events` (`NotificationKafkaListener`, group `paylink-notifications`), `paylink.reconciliation-events` (`ReconciliationKafkaListener`, group `paylink-reconciliation`), and a provisioned `paylink.payment-events.dlq`. The TopUpNet result (`BillerResultReceived`) deliberately stays an in-process Spring event.
*Consequences:* near-zero overhead on the hot path. Documented tech debt: `BillerGatewayService`, `AuthServiceImpl`, and `CustomUserDetailsService` still read a foreign repository directly.

**ADR-003: Data ownership and an append-only wallet ledger** (`docs/adr/003-data-ownership-and-immutable-ledger.md`; Accepted 2026-12-17)
*Context:* every money movement must be auditable, tamper-proof, and correct under concurrency; modules must not become one object graph.
*Decision 1:* no stored balance. `ledger_entry` rows (`TOP_UP`, `HOLD`, `RELEASE`, `CHARGE`, `REFUND`, `FEE_INCOME`, `COMMISSION`; buckets `AVAILABLE`/`HELD`) are posted in pairs by `WalletService.postPair`; balances are `SUM`s. Immutability in three layers: `@Immutable` entity with `updatable = false` columns, a `Repository` (not `JpaRepository`) exposing no update/delete, and the `LEDGER_IMMUTABLE` trigger. Concurrency via `PESSIMISTIC_WRITE` row locks (funding wallet first, then PLATFORM). Mistakes are corrected by compensating entries.
*Decision 2:* module-owned repositories; cross-module references are plain `Long` IDs with database foreign keys kept; JPA associations only inside one aggregate.
*Consequences:* full audit trail and re-derivable balances, at the cost of `SUM` reads that grow with history and a serialised PLATFORM-wallet lock on capture. The capture pair is not zero-sum (the bill amount leaves toward the biller), so daily reconciliation closes the loop.

<div class="pagebreak"></div>

### 2.3 Quality analysis (one page; full text in `docs/quality-analysis.md`)

**Performance.** *Pessimistic row locks* (`WalletRepository.findByIdForUpdate`, `PESSIMISTIC_WRITE`) serialise check-then-insert per wallet; `HardCase4ConcurrencyTest` shows exactly one of two concurrent holds succeeds. *Short transactions:* `PaymentService.pay` runs three phases, so the biller call (timeout `BILLER_TIMEOUT_SECONDS` = 10 s) holds no connection. *Indexes* (`idx_ledger_wallet_bucket`, `idx_payment_state_retry`, `idx_payment_customer_created`, `uk_idempotency_customer_key`) avoid scans on balance, retry, history, and idempotency lookups. *Async offload:* notifications leave the payment path via Kafka after commit. **Measured:** 6,000 actual payments in 60 s (99.87 payments/s, 12,000 HTTP reqs at 199.75 req/s), HTTP p95 = 285.27 ms, p99 = 478.55 ms (section 5.4).
*Limits:* balances are `SUM`s over `ledger_entry` (a periodic snapshot would cap read cost); `captureHold` locks the single PLATFORM wallet, serialising captures; topics have one partition, so consumers cannot scale horizontally yet.

**Availability.** *Stateless JWT* (`SessionCreationPolicy.STATELESS`, 15-minute tokens) lets any instance serve any request. *Biller fault isolation:* `BillerGatewayService` maps timeouts to `BillerResult.TIMEOUT`; the payment goes `UNKNOWN` with funds still `HELD`, and `UnknownPaymentRetryScheduler` re-queries at 1, 5, 15 minutes (`UNKNOWN_RETRY_MINUTES`); one failing biller never blocks the others. *Broker buffering:* events persist in the topic until consumed; `KafkaEventPublisher` swallows post-commit broker errors so an outage cannot undo a payment, and `NotificationService` retries failed channels at 30/120/600 s.
*Limits:* tokens cannot be revoked before expiry; no transactional outbox; single-node Kafka; the DLQ is provisioned but not wired; idempotency uses JVM-local lock stripes with `uk_idempotency_customer_key` as the multi-instance backstop.

**Modifiability.** *Modular monolith:* each package owns its entities and repositories; `DomainEventPublisher` hides the transport (`KafkaEventPublisher` or `SpringEventPublisher`, toggled by `paylink.notifications.kafka.enabled`). *Configuration table:* `ConfigurationService` reads 11 seeded keys (`DAILY_LIMIT_BASIC`, `SINGLE_PAYMENT_MAX`, `BILLER_TIMEOUT_SECONDS`, `UNKNOWN_RETRY_MINUTES`, ...) on each call, so limits and retry schedules change with an `UPDATE` and no redeploy. *Plug-and-play adapters:* `BillerAdapterFactory` collects every `BillerAdapter` bean by `billerCode()`; a new biller needs one adapter class and one `biller` row (`HardCase8PlugAndPlayBillerTest` adds `GasCoAdapter` with zero core edits). The ElectroCo v2 migration (section 4) touched **1** production Java file.
*Limits:* `CatalogService` still returns `Biller`/`BillerService` entities to `payment` and `reconciliation`, and `BillerGatewayService` injects `BillerRepository` directly.

<div class="pagebreak"></div>

### 2.4 Apache Kafka evolution diagram

Notifications and reconciliation moved from in-process Spring events (Step 1) to Apache Kafka 3.9.0 KRaft (Step 2) behind the unchanged `DomainEventPublisher` abstraction (ADR-001, ADR-004).

```mermaid
flowchart LR
  subgraph S1["Step 1: in-process Spring events"]
    A1[PaymentService] -->|SpringEventPublisher| A2["NotificationService<br/>@TransactionalEventListener AFTER_COMMIT"]
  end
  subgraph S2["Step 2: Apache Kafka 3.9.0 KRaft"]
    B1[PaymentService] -->|afterCommit| B2[KafkaEventPublisher]
    B2 --> T1[("paylink.payment-events")]
    T1 --> B3["NotificationKafkaListener<br/>group paylink-notifications"]
    B3 --> B4["NotificationService<br/>SMS / PUSH, retry 30s, 120s, 600s"]
    T1 -.-> DLQ[("paylink.payment-events.dlq<br/>(provisioned)")]
    R1["ReconciliationService<br/>submitSettlement"] -->|afterCommit| T2[("paylink.reconciliation-events")]
    T2 --> R2["ReconciliationKafkaListener<br/>group paylink-reconciliation"]
  end
  S1 ==>|ADR-004| S2
```

The runtime sequence below is `docs/design/payment-notification-kafka-flow.mmd` (Hard Case #5: an SMS outage leaves the SMS `PENDING` for retry while Push is still delivered, and the committed payment is untouched).

```mermaid
sequenceDiagram
    autonumber
    participant PS as PaymentService
    participant DB as PostgreSQL
    participant KP as KafkaEventPublisher
    participant K as Kafka
    participant NL as NotificationKafkaListener
    participant NS as NotificationService
    participant SMS as SMS Provider
    participant PUSH as Push Provider
    PS->>DB: Complete payment and capture held funds
    PS->>KP: Publish PaymentCompletedEvent
    KP->>KP: Register afterCommit synchronization
    PS->>DB: Commit transaction
    DB-->>KP: afterCommit callback
    KP->>K: Send PaymentNotificationEvent
    K-->>NL: Consume (paylink-notifications)
    NL->>NS: onPaymentCompleted(event)
    NS->>DB: Persist SMS and PUSH notifications
    NS->>SMS: Deliver SMS
    SMS--xNS: Provider outage
    NS->>DB: Keep SMS PENDING, schedule retry
    NS->>PUSH: Deliver PUSH
    PUSH-->>NS: Delivered
    NS->>DB: Mark PUSH DELIVERED
    Note over PS,DB: A notification-provider outage cannot roll back the committed payment.
```

*Trade-offs recorded in ADR-004:* delivery is at-least-once (consumers should be idempotent); there is no transactional outbox yet (production should add an outbox table + relay); one broker with replication factor 1 is for local development only.

<div class="pagebreak"></div>

## 3. Six-pattern catalogue and folder mapping

Each pattern has a before-snippet, a real AI prompt/answer, a critique, and final code in `docs/patterns/` (`strategy-and-observer.md`, `adapter-and-factory.md`, `state-and-command.md`, plus the `*-before-snippet.md` files and `docs/pattern5-code-before.txt`).

| # | Pattern | Problem solved | Critical AI-output fix (from the prompt log) | Folder mapping (`src/main/java/com/paylink/...`) |
| :-: | :--- | :--- | :--- | :--- |
| 1 | **Strategy** | Fee calculation was an inline `switch (rule.getFeeType())` | Rejected `doubleValue()` (breaks exact `BigDecimal` on 33.33 / 66.67 EGP boundaries) and a redundant factory `switch`; replaced by Spring `List<FeeStrategy>` indexed into an `EnumMap` via `supportedType()` (Prompt 6) | `fee/strategy/`: `FeeStrategy`, `FixedFeeStrategy`, `PercentageFeeStrategy`, `TieredFeeStrategy` |
| 2 | **Observer / event-driven** | Notifications coupled to `PaymentService`; SMS outage must not block Push or roll back a payment | Rejected pre-commit publishing and JPA entities in events; now immutable `PaymentNotificationEvent` sent in `afterCommit`; per-channel error handling; retry delays moved to `ConfigurationService` (Prompt 7) | `common/event/`: `DomainEventPublisher`, `KafkaEventPublisher`, `SpringEventPublisher`; `notification/messaging/NotificationKafkaListener`; `payment/service/BillerResultEventListener` |
| 3 | **Adapter** | Three billers with incompatible protocols, formats, and error models | ElectroCo v2 absorbed by one adapter (section 4) | `integration/adapter/`: `BillerAdapter`, `AbstractHttpBillerAdapter`, `ElectroCoAdapter`, `AquaCoAdapter`, `TopUpNetAdapter` |
| 4 | **Factory** | Selecting an adapter by biller code without `if/else` chains | `HardCase8PlugAndPlayBillerTest` proves a new `GasCoAdapter` plugs in with zero core edits | `integration/factory/BillerAdapterFactory` |
| 5 | **State** | Payment lifecycle rules in one central `switch` on `PaymentStatus` | Replaced by concrete state classes; illegal transitions rejected by the state, not by callers | `payment/state/`: `PaymentState`, `Initiated`, `FundsHeld`, `SentToBiller`, `Unknown`, `Failed`, `TerminalState` |
| 6 | **Command** | An `UNKNOWN` payment must be retried at 1, 5, 15 min without duplicating financial effects | Retry encapsulated as a command driven by a scheduler | `payment/command/`: `PaymentCommand`, `RetryUnknownPaymentCommand`; `payment/scheduler/UnknownPaymentRetryScheduler` |

**Payment lifecycle enforced by pattern 5:** `INITIATED -> FUNDS_HELD -> SENT_TO_BILLER -> COMPLETED | FAILED | UNKNOWN`; `UNKNOWN -> COMPLETED | FAILED`; `FAILED -> REFUNDED`; `COMPLETED`, `REFUNDED`, `REJECTED` are terminal.

**Where patterns meet requirements:** Strategy -> FR-16 / NFR-02 (exact money); Observer -> FR-22, FR-23 / Hard Case #5; Adapter + Factory -> FR-14, FR-15, NFR-04, Hard Cases #6, #8; State + Command -> FR-13 / Hard Cases #2, #3.

**Module-to-package map (all nine packages):**

| Package | Responsibility | Patterns present |
| :--- | :--- | :--- |
| `authentication` | Register/login (phone + password), JWT, roles | none |
| `biller` | Catalogue (billers, services, input fields), admin CRUD | none |
| `common` | Configuration service, audit, event abstraction, Kafka topics/config, exceptions | Observer |
| `fee` | Fee rules, promotions, agent commission | Strategy |
| `integration` | Biller adapters, factory, gateway service, TopUpNet callback controller | Adapter, Factory |
| `notification` | Bilingual SMS/Push receipts, retries, Kafka consumer | Observer |
| `payment` | Inquiry, idempotent pay, limits, state machine, UNKNOWN retries | State, Command |
| `reconciliation` | Settlement ingestion, discrepancy flagging, Kafka consumer | Observer |
| `wallet` | Append-only ledger, holds/captures/releases, top-ups, profile | none |

<div class="pagebreak"></div>

## 4. ElectroCo v2 change request

**Scenario:** ElectroCo released API v2 (new versioned paths, snake_case JSON, integer piasters instead of EGP decimals, mandatory HMAC-SHA256 request signing). Source: `docs/electroco-v2-change-report.md` (PR #61, Issue #26).

**Revision range:** base `0ee57f2` (`main` before PR #61) to head `af4a3df` (merge of PR #61, 2026-12-17).

```bash
git diff --stat 0ee57f2 af4a3df
```

```text
 docker-compose.yml                                 |  12 +-
 mock-billers/electroco/server.js                   | 805 +++++++++++----------
 .../integration/adapter/ElectroCoAdapter.java      | 130 +++-
 src/main/resources/application.properties          |   3 +
 .../integration/adapter/ElectroCoAdapterTest.java  | 166 ++++-
 .../factory/BillerAdapterFactoryTest.java          |   2 +-
 .../integration/support/EmbeddedBillerMocks.java   |  36 +-
 7 files changed, 703 insertions(+), 451 deletions(-)
```

| Change | v1 -> v2 |
| :--- | :--- |
| Paths | `GET /api/v1/bills/{meter}` -> `/api/v2/bills/{meter_ref}`; `POST /api/v1/payments` -> `/api/v2/payments`; `GET /api/v1/payments/{ref}` -> `/api/v2/payments/{tx_ref}` |
| Fields | camelCase -> snake_case (`meterNumber` -> `meter_ref`, `amountDue` -> `amount_piasters`, `billerReference` -> `biller_tx_ref`, ...) |
| Money | EGP decimal strings -> exact integer piasters (`BigDecimal` x 100, `setScale(0, RoundingMode.UNNECESSARY).longValueExact()`; no floating point) |
| Security | `X-ElectroCo-Timestamp` + `X-ElectroCo-Signature` (`HmacSHA256` over `<timestamp>.<METHOD>.<path>.<rawBody>`); mock enforces +/-300 s skew, returns `401` on failure |

**Impact isolation.** Only **one** production Java file changed (`ElectroCoAdapter.java`); the other six files are config, the mock server, and tests. Path-filtered `git diff --stat 0ee57f2 af4a3df` over `wallet`, `payment`, `fee`, `notification`, `reconciliation`, `biller`, `authentication`, `common`, `AquaCoAdapter`, `TopUpNetAdapter`, `BillerAdapter`, `BillerAdapterFactory`, `BillerGatewayService`, and `CallbackController` is **empty** (commands in the change report). This is the payoff of Adapter + Factory: modifiability demonstrated, not claimed. *Disclosure:* PR #61 also widened the Kafka healthcheck timings in `docker-compose.yml` (interval 10 s -> 15 s, timeout 10 s -> 30 s, start period 15 s -> 30 s).

<div class="pagebreak"></div>

## 5. Test results

### 5.1 Hard Cases (8/8 verified)

| # | Scenario | Automated verification |
| :-: | :--- | :--- |
| 1 | 100x concurrent idempotent payment requests: one financial effect | `payment/HardCase1IdempotencyTest` |
| 2 | ElectroCo 12 s timeout -> `UNKNOWN`, funds stay `HELD`, 1/5/15 min retries | `integration/HardCases2_3_6_Nfr05IntegrationTest` |
| 3 | AquaCo SOAP refusal -> `FAILED -> REFUNDED` | `integration/HardCases2_3_6_Nfr05IntegrationTest` |
| 4 | 100x concurrent wallet holds: balance never negative | `wallet/HardCase4ConcurrencyTest` |
| 5 | SMS outage isolated over Kafka; payment unaffected, Push delivered | `notification/HardCase5NotificationKafkaIntegrationTest` |
| 6 | 100x duplicate TopUpNet HMAC callbacks: one effect | `integration/HardCases2_3_6_Nfr05IntegrationTest` |
| 7 | Settlement mismatch reconciliation (status/amount/missing), no wallet mutation | `reconciliation/HardCase7ReconciliationTest` |
| 8 | Plug-and-play `GasCoAdapter` with zero core-module edits | `integration/HardCase8PlugAndPlayBillerTest` |

### 5.2 Automated tests and coverage

**424 tests passing, 0 failures, 0 errors, 0 skipped** (`./mvnw clean verify`; integration tests on real PostgreSQL 16 and `@EmbeddedKafka`; H2 deliberately not used, see Prompt 9). Checkstyle runs first (`./mvnw checkstyle:check`).

| JaCoCo (line) | Covered / total | Coverage | Gate |
| :--- | :---: | :---: | :---: |
| Domain packages (service, state, strategy, command, adapter, factory, listener) | 2,526 / 2,644 | **95.54%** | >= 70% (enforced by `jacoco:check`) |
| Overall | 3,001 / 3,165 | **94.82%** | n/a |

### 5.3 TDD commit log and AI prompt-log statistics

Red-green-refactor evidence (commit order preserved in `git log`; `150` commits across all branches):

| Area | Red (failing test) | Green (`feat`) | Refactor |
| :--- | :--- | :--- | :--- |
| Exceptions + config service | `2fa84dd` test | `965feac` feat | `ff62093` refactor |
| Wallet ledger (TDD #1) | `c9dcf3e` test(wallet) | `d543e8e` feat | `c167ba4` refactor |
| Fee calculation (TDD #2) | `ff090bd` test(fee) | `deced64` feat | `41bce92` refactor (Strategy) |
| Payment state machine (TDD #3) | `85aa4d5` test(payment) | `e6b9510` feat | `e279841` refactor (concrete State) |
| Biller adapters / factory | `6a08638` test(integration) | `91ae059` feat | `db3e441` refactor (shared HTTP base) |
| Payment inquiry / idempotent pay | `e482dfd` test(payment) | `892d119` feat | `11949d6` refactor |

**Prompt log** (`docs/prompt-log.md`): **13** entries = 5 Phase 1 + 8 Phase 2. **9 Rejected/Fixed** (3 in Phase 1: #2, #3, #4; 6 in Phase 2: #6, #7, #8, #9, #12, #13) and **4 Accepted** (#1, #5, #10, #11). Highest-value rejections: `doubleValue()` fee math (#6), pre-commit events carrying JPA entities (#7), a H2 test database (#9), and a `10 ms` TopUpNet callback delay that raced `SENT_TO_BILLER` (#12).

### 5.4 NFR-03 load test (`docs/performance-report.md`)

k6 `constant-arrival-rate`, **100 payment workflows/s x 60 s** (2 HTTP calls per payment = 200 HTTP req/s) against the full Compose stack on a warm JVM, 240 pre-funded wallets (80 per biller), AquaCo `mode=benchmark`, TopUpNet `callbackDelayMs=500`.

| Metric | Target | Result |
| :--- | :--- | :--- |
| **Actual payments (`payment_workflows`)** | **6,000 (100 payments/s)** | **6,000 / 6,000 (99.87 payments/s)**, 2,000 per biller |
| HTTP requests (`http_reqs`) & checks | 12,000 (200 req/s), >99% | **12,000 / 12,000 (199.75 req/s)**, checks **100.00%** |
| Error rate / dropped iterations | < 1% / 0 | **0.00%** / **0** |
| HTTP latency p95 / p99 | low tail | **285.27 ms** / **478.55 ms** (avg 88.38 ms, med 53.33 ms, max 988.60 ms) |
| Final payment states | all settled | **6,000 `COMPLETED`** (0 failed / unknown / pending) |
| Ledger integrity (post-run SQL) | exact | **0.00 EGP** drift (286,500.00 EGP charged, 12,000.00 EGP fee income, 0 negative wallets) |

<div class="pagebreak"></div>

## 6. CI/CD, local deploy/rollback, and deployment comparison

### 6.1 CI/CD pipeline (`.github/workflows/ci.yml`, workflow "PayLink CI")

Triggers: push to `main`, `feat/**`, `fix/**`, `docs/**`, `test/**`; pull requests into `main`.

| Job | Runner | Steps |
| :--- | :--- | :--- |
| `build-lint-test` | `ubuntu-latest` + `postgres:16-alpine` service | checkout -> JDK 21 (Temurin, Maven cache) -> `./mvnw checkstyle:check` -> `./mvnw clean verify` (tests + **JaCoCo >= 70% gate**) -> upload JaCoCo report artifact -> build Docker images (backend + 3 mock billers) |
| `deploy-local` | `self-hosted`, only on push to `main`, `needs: build-lint-test` | tag running `<project>-app:latest` as `:previous` -> `docker compose up -d --build` -> `./scripts/healthcheck.sh` -> **on failure** `./scripts/rollback.sh` |

### 6.2 Local deploy and rollback

```bash
docker compose up -d --build     # deploy (command 1)
./scripts/healthcheck.sh         # verify (command 2): app :8080, ElectroCo :8081, AquaCo :8082, TopUpNet :8083, Kafka :29092
./scripts/rollback.sh            # rollback: retag :previous -> :latest, recreate only `app`, --no-build
```

`healthcheck.sh` retries each target up to 30 times at 3 s intervals and exits non-zero on any failure. `rollback.sh` preserves the `postgres_data` and `kafka_data` volumes and refuses to run if no `:previous` image exists. Rolling back the image does not revert Flyway migrations; migrations are forward-only. Confirm success with `./scripts/healthcheck.sh`, `curl -f http://localhost:8080/actuator/health` (`{"status":"UP"}`), and by comparing `docker inspect --format '{{.Image}}' paylink-app` with the `:previous` image ID (full procedure: `docs/deployment.md`).

### 6.3 Deployment comparison (one page; full text in `docs/deployment-comparison.md`)

| Dimension | Local Docker Compose | Cloud VM (EC2 / Azure VM) | Managed containers (ECS Fargate / Cloud Run) |
| :--- | :--- | :--- | :--- |
| **Best fit** | Development, CI, demos, integration tests | Small production / pilot with familiar VM operations | Elastic production with minimal host operations |
| **Cost** | Lowest cash cost; uses an existing Docker host | VM, storage, backup, network, and load-balancer charges continue at low utilisation; managed Postgres/Kafka extra | Usage- or capacity-based; Cloud Run can scale to zero; Postgres and Kafka still billed |
| **Scaling** | Manual container recreation; no autoscaler or HA; Postgres and single-node Kafka are bottlenecks | Vertical resize; horizontal needs load balancer, replicas, health checks, autoscaling | Native CPU/concurrency-based horizontal scaling and rolling revisions; data services need separate capacity and HA |
| **Risk** | Host/volume/secret loss, `replication-factor=1` Kafka, dev defaults, no AZ resilience | OS patch drift, SSH exposure, disk exhaustion, manual deploys, AZ loss unless HA designed | IAM/secret misconfiguration, cold starts, DB connection spikes, autoscaling limits |

**PayLink implications.** Mock billers are test support, not production services. Postgres needs backups, encryption, pooling, migration ownership, and managed or separate HA. Kafka needs multi-broker replication, DLQ alerting, and replay-safe consumers. At 100 payments/s, app replicas, DB connections, Kafka producers, and biller limits must scale together; autoscaling alone does not prevent database saturation or biller timeout cascades. **Recommendation:** keep Docker Compose for development and CI; choose **ECS Fargate or Cloud Run** for production; use a Cloud VM only as a fallback for a small pilot that accepts patching and HA operations. Controls: immutable images, private networking, a secrets manager, load balancer + health probes, centralised logs/metrics, tested rollbacks, and a production migration strategy.

<div class="pagebreak"></div>

## 7. AI lessons learned

Source: `docs/prompt-log.md`. **13 entries** (5 Phase 1 + 8 Phase 2); **9 Rejected/Fixed** (Phase 1: #2, #3, #4; Phase 2: #6, #7, #8, #9, #12, #13) and **4 Accepted** (#1, #5, #10, #11), so about 69% of AI output needed human correction. By tool: Antigravity 7 entries, ChatGPT 4, Gemini 1, Claude 1. By author: Omar Wael 7, amr khaled 4, Amr Tamer 2.

| Prompt | What the AI got wrong | What we changed | Lesson |
| :-: | :--- | :--- | :--- |
| #4 (Phase 1) | Asked an open question the brief already answered (whether the 5,000 EGP limit comes from configuration) | Rejected; Section 2.6 already requires configurable rules | Give the AI the brief's fixed rules, or it re-asks them |
| #3 (Phase 1) | Left an unfinished placeholder in the idempotency story | Replaced with a concrete summary, verified by `HardCase1IdempotencyTest` | Tie every AI-written requirement to a test |
| #6 | `doubleValue()` in `PercentageFeeStrategy` and a redundant factory `switch` | Rejected both; exact `BigDecimal`, Spring `List<FeeStrategy>` into an `EnumMap` | State NFR-02 (exact money) in the prompt; review every numeric type |
| #7 | Published events before commit with JPA entities inside; one `try/catch` for SMS and Push; hardcoded retry delays | Immutable `PaymentNotificationEvent` sent in `afterCommit`; per-channel handling; delays in `ConfigurationService` | AI ignores transaction boundaries unless told |
| #8 | Two bugs surfaced in earlier generated code: the admin's phone number logged as `user_id`; HTTP 500 instead of 400 on bad promotion dates | Fixed both, with security tests | Use AI to audit its own earlier output with coverage data |
| #9 | Suggested H2 for integration tests | Rejected; PostgreSQL 16 only (`TIMESTAMPTZ`, regex `CHECK`, triggers) | Test on the production database engine |
| #12 | A 10 ms TopUpNet callback delay raced `SENT_TO_BILLER` and caused `ObjectOptimisticLockingFailureException` | Restored `callbackDelayMs=500`; re-run passed 6,000/6,000 | Tuning a benchmark to be faster can hide or create races |
| #13 | `@redocly/cli lint` errors in the generated OpenAPI; `/v3/api-docs.yaml` returned 401 | Permitted the path in `SecurityConfig`; customizer fixes; 0 errors | Validate generated specs with a linter and a contract test |

**Takeaways.** (1) Every accepted change was verified by a test, a linter, or a database constraint, never by reading alone. (2) The most serious AI errors were silent: floating-point money, events leaking before commit, wrong actor IDs in audit rows. (3) Prompts that named the non-functional requirement (exact decimals, post-commit publishing, PostgreSQL-only tests) produced the fewest rejections. (4) Phase 2 had a higher share of corrections (6 of 8) than Phase 1 (3 of 5), because the work moved from prose to concurrent, transactional code.
