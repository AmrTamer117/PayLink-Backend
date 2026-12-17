# ADR-003: Data ownership and an append-only wallet ledger

- **Status:** Accepted
- **Date:** 2026-12-17
- **Decision owners:** PayLink engineering team

## Context

PayLink is a modular monolith on a single PostgreSQL 16 schema managed by Flyway (`V1__init.sql` to `V4__payment_unknown_since.sql`). Two linked decisions shape how money and data are handled:

1. **Ledger design.** How wallet balances are represented so that every movement of funds is auditable, cannot be silently altered, and stays correct under concurrent payments.
2. **Data ownership and coupling.** How modules (`wallet`, `payment`, `biller`, `fee`, `integration`, `notification`, `reconciliation`, `authentication`) refer to each other's data without becoming one tangled object graph.

## Decision

### Decision 1: Append-only paired ledger, no stored balance

The `wallet` table stores no balance. `Wallet` holds identity (`userId`, `walletType`, `currency`) and a `@Version` column. All money lives in `ledger_entry` (`LedgerEntry`), which has a signed `amount`, an `entry_type` (`TransactionType`: `TOP_UP`, `HOLD`, `RELEASE`, `CHARGE`, `REFUND`, `FEE_INCOME`, `COMMISSION`) and a `balance_type` (`BalanceBucket`: `AVAILABLE` or `HELD`). A balance is computed on demand by `LedgerEntryRepository.sumAmountByWalletIdAndBalanceType`, `sumAvailableBalance` and `sumHeldBalance`.

`WalletService` posts related entries together in one transaction through `postPair`:

| Operation | Entry 1 | Entry 2 |
|---|---|---|
| `holdFunds` | `HOLD`, `AVAILABLE`, `-total` | `HOLD`, `HELD`, `+total` |
| `releaseHold` | `RELEASE`, `HELD`, `-total` | `RELEASE`, `AVAILABLE`, `+total` |
| `captureHold` | `CHARGE`, `HELD`, `-total` (funding wallet) | `FEE_INCOME`, `AVAILABLE`, `+fee` (single PLATFORM wallet) |

A top-up (`creditTopUp`) is a single `TOP_UP` entry on `AVAILABLE`. In `captureHold` the bill amount (`total - fee`) leaves the ledger towards the biller. It is therefore not a closed zero-sum double-entry system, and the daily settlement comparison in the `reconciliation` module closes that loop. Mistakes are never edited. They are corrected with new compensating entries such as `RELEASE` or `REFUND`.

Immutability is enforced in three layers:

1. `LedgerEntry` is annotated `@Immutable` and every column is `updatable = false`.
2. `LedgerEntryRepository` extends `Repository`, not `JpaRepository`, so it exposes only `save`, `saveAll` and read queries. There is no `delete` or `update` method.
3. The `trg_ledger_entry_immutable` trigger (`V2__immutability_triggers.sql`) rejects any `UPDATE` or `DELETE` with `LEDGER_IMMUTABLE` (SQLSTATE `23001`). `ImmutabilityTriggersTest` and `DbIntegrityAndSchemaTest` verify this.

Concurrency is handled by `WalletRepository.findByIdForUpdate` and `findByUserIdForUpdate` (`PESSIMISTIC_WRITE`). A wallet row is locked before its balance is summed and the new entries are inserted. `captureHold` locks the funding wallet first and then the PLATFORM wallet, always in that order.

### Decision 2: Module-owned repositories with ID references

Each module owns its entities and repositories. Across modules, entities hold plain `Long` identifiers rather than JPA associations:

- `Payment` holds `customerId`, `billerId`, `serviceId`, `fundingWalletId` and `inquiryId`.
- `LedgerEntry` holds `walletId`, `paymentId`, `refundRequestId` and `performedByUserId`.
- `ReconciliationItem` holds `paymentId`, and `Promotion` and `FeeRule` hold `billerId` and `serviceId`.

JPA associations (`@OneToMany` and `@ManyToOne`) exist only inside one module's aggregate:

- `Biller` → `BillerService` → `InputField`
- `ReconciliationReport` → `ReconciliationItem`
- `Payment` → `PaymentTransition`

Database foreign keys (for example `fk_payment_biller`, `fk_ledger_entry_wallet`) are kept, so referential integrity is still guaranteed by PostgreSQL even though the Java object graph is decoupled.

Cross-module access goes through a service facade and not another module's repository:

- `CatalogService` (`getActiveBiller`, `findBillerById`, `getActiveService`)
- `WalletService` (`holdFunds`, `captureHold`, `releaseHold`, and `getCustomerProfile` returning `CustomerProfileDto`)
- `PaymentService.findPaymentsForDate`, used by `reconciliation`
- `BillerGatewayService`

## Alternatives considered

### Ledger design

| Option | Advantages | Disadvantages |
|---|---|---|
| **A. Append-only paired ledger, balance derived (chosen)** | Full audit trail of every movement; history cannot be rewritten (trigger plus `@Immutable`); balance can always be re-derived and checked; `HOLD`/`RELEASE`/`CHARGE` map cleanly onto the payment states `FUNDS_HELD`, `FAILED` and `UNKNOWN`; refunds are ordinary new rows | Balance reads are `SUM` queries that grow with history (served by `idx_ledger_wallet_bucket`); correctness needs the pair posted in one transaction and a wallet lock; more rows to store; the capture pair is not zero-sum |
| **B. Mutable balance column on `wallet`** | O(1) balance read; simplest code and schema; no aggregate query | Updates overwrite history, so a separate audit trail is still needed and can drift from the balance; a bug or manual SQL can silently change money; lost updates unless the row is locked or versioned; cannot be protected by an immutability trigger because the column must be updated |
| **C. Hybrid: ledger plus a cached balance column or periodic snapshot** | Fast reads while keeping the ledger as the source of truth | Two sources to keep consistent; extra write on the hot wallet row; not needed at current volume, so deferred |

**Rationale.** Auditability and tamper resistance matter more than read speed for a payment system, and the platform's balance reads use an indexed `SUM` over one wallet. Option B was rejected because it cannot be made append-only. Option C is the planned optimisation if `SUM` cost becomes measurable.

### Data ownership and coupling

| Option | Advantages | Disadvantages |
|---|---|---|
| **A. Module-owned repositories with ID references (chosen)** | Modules can change schema, entities and caching independently; no accidental lazy loading or N+1 across modules; a module can later be extracted into a service because it already talks through IDs and facades; DB foreign keys still protect integrity | Cross-module reads need an extra lookup by ID or a facade call (for example resolving `Biller::getName` when building a payment response); no single-query joins across modules; boundaries rely on discipline, because Java visibility alone does not stop a direct repository import |
| **B. Cross-module JPA joins (`@ManyToOne` from `Payment` to `Biller`, `Wallet` to `Account`, and so on)** | Convenient navigation and one-query joins; less lookup code | One large entity graph; a change in `biller` forces changes in `payment`; lazy-loading and cascade surprises; hard to test modules in isolation; blocks later extraction |
| **C. Separate database or schema per module** | Strongest isolation | Loses ACID transactions across `holdFunds` plus the `payment` row, requires sagas, and is far too heavy for a single deployable |

**Rationale.** Option A keeps the strong consistency we need inside one PostgreSQL transaction (hold funds and record the payment) while keeping the code boundaries needed for modifiability. Option C was rejected as premature, and option B as too tightly coupled.

## Consequences and trade-offs

- Balance correctness depends on the pessimistic wallet lock, not on `@Version`. `WalletService` never modifies the `Wallet` row, so its version does not change. `HardCase4ConcurrencyTest` verifies that exactly one of two concurrent holds succeeds and that ledger sums match.
- The single PLATFORM wallet is locked by every `captureHold`, which makes it a contention point. Balance `SUM` cost grows with ledger size, and a snapshot (option C) is the planned mitigation.
- No database constraint checks that a pair nets to zero. This is enforced in `WalletService` and covered by tests. Refunds and reconciliation (`REFUND`, `refund_request_id`) must also follow the append-only rule.
- **Known boundary deviations to fix:**
  - `CatalogService` returns `Biller` and `BillerService` entities to `payment` and `reconciliation` (`PaymentService` navigates `service.getBiller().getId()`).
  - `BillerGatewayService` injects `BillerRepository` directly.
  - `authentication` uses `AccountRepository` and `Account` from `wallet`.
  - `fee` imports `BillerStatus` from `biller`.
- Recommended follow-up: return DTOs (as `getCustomerProfile` already does) and add an architecture test (for example ArchUnit) that forbids cross-module repository imports.
