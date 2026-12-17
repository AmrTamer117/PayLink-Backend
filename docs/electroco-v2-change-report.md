# ElectroCo API v2 Change Request Report

This report documents the actual scope and isolated impact of the **ElectroCo API v2** migration merged to `main` in **Pull Request #61** (GitHub Issue #26 / Plan Order #18, branch `fix/p3-electroco-v2`).

---

## 1. Exact Git Revision Range & Verbatim `git diff --stat`

- **Base commit (`main` immediately before PR #61):** `0ee57f2` (`0ee57f21eb031d90d7d3adc0e406142d0d85570a`, i.e., `af4a3df^1`)
- **Head commit (PR #61 merge on `main`):** `af4a3df` (`af4a3df0ddbd65cbfff143229bc38f2d518fd5cc`, `Merge pull request #61 from AmrTamer117/fix/p3-electroco-v2`, merged `2026-12-17`)

Command run:

```bash
git diff --stat 0ee57f2 af4a3df
```

Verbatim output:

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

---

## 2. Summary of Actual ElectroCo API v2 Contract Changes

Verified directly against `git diff 0ee57f2 af4a3df` on `ElectroCoAdapter.java` and `mock-billers/electroco/server.js`:

1. **Versioned REST Paths:**
   - Bill inquiry: `GET /api/v1/bills/{meter}` → `GET /api/v2/bills/{meter_ref}`
   - Bill payment: `POST /api/v1/payments` → `POST /api/v2/payments`
   - Status query: `GET /api/v1/payments/{ref}` → `GET /api/v2/payments/{tx_ref}`
   - Daily CSV settlement download remains `GET /settlement/{date}` (now emitting the v2 CSV header `tx_ref,biller_tx_ref,meter_ref,amount_piasters,currency,status,paid_at`).
2. **Renamed JSON Fields (camelCase → snake_case):**
   - Inquiry input lookup accepts `meterNumber`, `meter_number`, or `meter_ref`.
   - Inquiry response fields: `meterNumber` → `meter_ref`, `customerName` → `customer_name`, `amountDue` → `amount_piasters`, `billingMonth` → `billing_month`.
   - Payment request fields: `reference` → `tx_ref`, `meterNumber` → `meter_ref`, `amount` → `amount_piasters`.
   - Payment / status response fields: `billerReference` → `biller_tx_ref`, `paidAt` → `paid_at`.
   - Added `UNAUTHORIZED` error-code normalization (`"ElectroCo authentication failed"`) in `ElectroCoAdapter.normalizeErrorReason(...)`.
3. **Money Format Change (EGP Decimal Strings → Exact Integer Piasters):**
   - Outbound payment amounts are converted in `ElectroCoAdapter.moneyToPiasters(BigDecimal)` using `amount.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.UNNECESSARY).longValueExact()` (1 EGP = 100 piasters, zero floating-point math).
   - Inbound inquiry amounts are converted back via `piastersToMoney(long)` (`BigDecimal.valueOf(piasters, 2)`).
   - `mock-billers/electroco/server.js` parses and stores all amounts as exact `BigInt` piasters and validates `amount_piasters` as a positive safe integer.
   - `ElectroCoAdapter.parseSettlementFile(...)` parses v2 integer-piaster CSV rows (`tx_ref,...`) while preserving compatibility with v1 decimal CSV rows (`reference,...` or decimal-point values).
4. **Outbound HMAC-SHA256 Request Signing:**
   - Every `/api/v2/*` request from `ElectroCoAdapter` now attaches:
     - `X-ElectroCo-Timestamp`: Unix epoch seconds (`Instant.now().getEpochSecond()`).
     - `X-ElectroCo-Signature`: lowercase hex `HmacSHA256` over the canonical string `"<timestamp>.<METHOD>.<path>.<rawBody>"` using `paylink.billers.electroco.shared-secret` (`ELECTROCO_SHARED_SECRET`).
   - `mock-billers/electroco/server.js` enforces both headers on all `/api/v2/*` routes with a `±300s` clock-skew check and constant-time `crypto.timingSafeEqual` verification, returning HTTP `401` (`UNAUTHORIZED`) on missing, expired, or invalid signatures.

---

## 3. Exact Accounting of All 7 Files in the Diff

| File | Category | What Actually Changed in `0ee57f2..af4a3df` |
| :--- | :--- | :--- |
| `src/main/java/com/paylink/integration/adapter/ElectroCoAdapter.java` | Production Java (ElectroCo only) | Migrated URLs, snake_case fields, piaster conversion, HMAC-SHA256 signing headers, 4-arg `@Autowired` constructor (retaining 3-arg overload), and v2/v1 CSV settlement parsing. **Only production Java file modified.** |
| `src/main/resources/application.properties` | ElectroCo config | Added `paylink.billers.electroco.shared-secret=${ELECTROCO_SHARED_SECRET:...}` (+2 trailing blank lines). |
| `mock-billers/electroco/server.js` | ElectroCo mock server | Migrated standalone Node.js ElectroCo mock server to `/api/v2/*`, integer `BigInt` piasters, HMAC-SHA256 header verification, and v2 settlement CSV header. |
| `docker-compose.yml` | Compose config *(note incidental Kafka healthcheck edit)* | Added `ELECTROCO_SHARED_SECRET` env var to `mock-electroco` and `app`. **Transparent disclosure:** PR #61 also widened the `kafka` service healthcheck timings in this file (`interval: 10s → 15s`, `timeout: 10s → 30s`, `start_period: 15s → 30s`). |
| `src/test/java/com/paylink/integration/adapter/ElectroCoAdapterTest.java` | ElectroCo unit tests | Updated mock responses and assertions for `/api/v2/*`, integer piasters, HMAC signature verification, `UNAUTHORIZED` mapping, and v2 CSV settlement parsing. |
| `src/test/java/com/paylink/integration/support/EmbeddedBillerMocks.java` | Embedded ElectroCo test mock | Updated only the inner `ElectroCoMock` helper class to serve `/api/v2/bills/` and `/api/v2/payments` with signature header checks, snake_case JSON, and `amount_piasters`. |
| `src/test/java/com/paylink/integration/factory/BillerAdapterFactoryTest.java` | Test config (1 line) | Updated 1 line in the test-only `SpringPlugAndPlayConfig` bean method to pass the 4th test secret argument to `new ElectroCoAdapter(...)`. **Zero lines changed in production `BillerAdapterFactory.java`.** |

---

## 4. Proof That Non-ElectroCo Modules Were Not Edited

Re-running path-filtered `git diff --stat 0ee57f2 af4a3df` across every other module and every non-ElectroCo integration production file produces **empty output**:

```bash
git diff --stat 0ee57f2 af4a3df -- src/main/java/com/paylink/wallet src/test/java/com/paylink/wallet
# (empty output)

git diff --stat 0ee57f2 af4a3df -- src/main/java/com/paylink/payment src/test/java/com/paylink/payment
# (empty output)

git diff --stat 0ee57f2 af4a3df -- src/main/java/com/paylink/fee src/test/java/com/paylink/fee src/test/java/com/paylink/FeeServiceTest.java src/test/java/com/paylink/AdminPromotionControllerTest.java
# (empty output)

git diff --stat 0ee57f2 af4a3df -- src/main/java/com/paylink/notification src/test/java/com/paylink/notification
# (empty output)

git diff --stat 0ee57f2 af4a3df -- src/main/java/com/paylink/reconciliation src/test/java/com/paylink/reconciliation
# (empty output)

git diff --stat 0ee57f2 af4a3df -- src/main/java/com/paylink/biller src/test/java/com/paylink/biller src/test/java/com/paylink/CatalogControllerTest.java src/test/java/com/paylink/CatalogServiceImplTest.java
# (empty output)

git diff --stat 0ee57f2 af4a3df -- src/main/java/com/paylink/authentication src/main/java/com/paylink/common
# (empty output)

git diff --stat 0ee57f2 af4a3df -- src/main/java/com/paylink/integration/adapter/AquaCoAdapter.java src/main/java/com/paylink/integration/adapter/TopUpNetAdapter.java src/main/java/com/paylink/integration/adapter/BillerAdapter.java src/main/java/com/paylink/integration/adapter/AbstractHttpBillerAdapter.java src/main/java/com/paylink/integration/factory/BillerAdapterFactory.java src/main/java/com/paylink/integration/service/BillerGatewayService.java src/main/java/com/paylink/integration/controller/CallbackController.java
# (empty output)
```

### Modifiability Takeaway
Because `ElectroCoAdapter` encapsulates all ElectroCo protocol details behind `BillerAdapter` (Pattern #3) and is discovered dynamically through `BillerAdapterFactory` (Pattern #4), a breaking third-party API upgrade — changing endpoint paths, renaming JSON fields, switching EGP decimals to integer piasters, and introducing HMAC-SHA256 request signing — required editing **only 1 production Java file** (`ElectroCoAdapter.java`) with **zero changes** to `wallet`, `payment`, `fee`, `notification`, `reconciliation`, `biller`, `authentication`, `common`, `AquaCoAdapter`, `TopUpNetAdapter`, `BillerAdapter`, `BillerAdapterFactory`, `BillerGatewayService`, or `CallbackController`.
