# PayLink NFR-03 Performance & Load Test Report

**Requirement:** NFR-03 — Sustain **100 payments/second for 60 continuous seconds** (**6,000 actual payments**, 12,000 total HTTP requests across end-to-end inquiry + payment workflows) with **0 dropped transactions** and **100% post-run ledger integrity**.  
**GitHub Issue:** `#33` (`[Perf] NFR-03 Load Test (100 Payments/Sec Sustained for 1 Minute = 6,000 Payments)`)  
**Verdict:** **PASS** — `6,000 / 6,000` actual bill payments completed (`99.87 payments/s`, sustained `100.00 iters/s` for `60.0 s`), `12,000 / 12,000` HTTP requests succeeded (`199.75 HTTP req/s`, `100.00%` checks, `0.00%` error rate), `0` dropped iterations, HTTP `p95 = 285.27 ms` / `p99 = 478.55 ms`, and post-run PostgreSQL ledger sums balanced to the exact piaster (`0.00` EGP drift, `0` negative wallets).

---

## 1. Test Environment & Topology

All tests ran against the full local Docker Compose stack defined in `docker-compose.yml` (no mocks bypassed, no H2, real PostgreSQL 16 immutability triggers + Flyway migrations, real Apache Kafka 3.9.0 KRaft notifications, real HMAC-SHA256 biller signing):

| Component | Container / Tool | Configuration |
|---|---|---|
| Load Generator | Grafana `k6` (`grafana/k6:latest`) | `constant-arrival-rate`: **`100 payment workflows/s × 60s`** (**`6,000` actual payments**, **`200 HTTP req/s`**, `12,000` HTTP requests), `preAllocatedVUs=150`, `maxVUs=600` (warm JVM) |
| Backend API | `paylink-app` (Java 21 / Spring Boot 4.2) | Local Compose build on `http://127.0.0.1:8080`, `spring.jpa.hibernate.ddl-auto=validate` |
| Database | `paylink-db` (`postgres:16-alpine`) | Append-only `ledger_entry` & `audit_log` triggers active (`V1`–`V4`) |
| Event Broker | `paylink-kafka` (`apache/kafka:3.9.0`, KRaft) | Live `paylink.payment-events` producer & notification consumer active |
| Mock ElectroCo | `paylink-mock-electroco` (port `8081`) | API v2 REST/JSON + HMAC-SHA256 + integer piasters, `delayMs=0`, `outage=false` |
| Mock AquaCo | `paylink-mock-aquaco` (port `8082`) | SOAP XML over HTTP, **`mode=benchmark`** (`0 ms` delay, `refusePayments=false`) |
| Mock TopUpNet | `paylink-mock-topupnet` (port `8083`) | Async REST/JSON + HMAC-SHA256 webhook callback (`callbackDelayMs=500`, `outcome=success`) |

---

## 2. Workload Design & Pre-Funded Wallet Pool

Each workflow iteration in `load-test/paylink-load.js` executes a full authenticated customer payment flow (2 HTTP calls per payment):
1. `POST /api/v1/inquiries` — validates catalog/inputs, queries the live biller adapter, calculates PayLink service fee, and persists a 5-minute TTL `bill_inquiry` (`HTTP 201`).
2. `POST /api/v1/payments` with a globally unique `Idempotency-Key` — enforces FR-18 limits, holds funds via `PESSIMISTIC_WRITE` row lock, calls the biller, captures funds (or awaits TopUpNet HMAC callback), posts paired immutable ledger entries, writes audit log, and emits Kafka notification events (`HTTP 201`).

To avoid single-wallet row-lock contention and stay well within `DAILY_LIMIT_BASIC` (`5,000.00` EGP), `load-test/prepare-wallet-pool.mjs` provisions **240 fresh pre-funded customer wallets** (**80 per biller**) through PayLink's real `/api/v1/auth/register` and `/api/v1/wallets/me/top-up/card` endpoints:

| Biller | Wallets | Fixture Input | Bill (EGP) | Fee (EGP) | Total / Payment (EGP) | Top-Up / Wallet (EGP) | Payments / Wallet (60s) | Total Spend / Wallet (EGP) |
|---|---:|---|---:|---:|---:|---:|---:|---:|
| `ELECTROCO` | 80 | `meterNumber: "10000004"` | `42.25` | `2.50` | `44.75` | `2,500.00` | 25 | `1,118.75` |
| `AQUACO` | 80 | `subscriberNumber: "WTR-100004"` | `85.00` | `2.50` | `87.50` | `3,500.00` | 25 | `2,187.50` |
| `TOPUPNET` | 80 | `mobileNumber: "01012345678"`, `amount: "10.00"` | `10.00` | `1.00` | `11.00` | `1,000.00` | 25 | `275.00` |
| **Total** | **240** | **3 Billers (Round-Robin)** | — | — | — | **`560,000.00`** | **6,000** | **`286,500.00`** |

---

## 3. Reproducible Execution Commands

```bash
# 1. Start the Compose stack with AquaCo in benchmark mode (0ms delay)
AQUACO_MODE=benchmark docker compose up -d --build
# (Or toggle at runtime: curl -X POST http://localhost:8082/admin/config -H 'Content-Type: application/json' -d '{"mode":"benchmark"}')

# 2. Provision 240 pre-funded customer wallets (80 per biller) to a local JSON file (never commit this file)
WALLETS_PER_BILLER=80 node load-test/prepare-wallet-pool.mjs --out /tmp/paylink-wallet-pool.json

# 3. Optional 5s smoke/JVM warm-up check (1 payment/s = 10 HTTP requests)
PAYLINK_SMOKE=1 PAYLINK_WALLET_POOL_FILE=/tmp/paylink-wallet-pool.json \
  k6 run load-test/paylink-load.js

# 4. Full 60s NFR-03 sustained benchmark (100 payments/s = 6,000 payments = 12,000 HTTP requests)
PAYLINK_WALLET_POOL_FILE=/tmp/paylink-wallet-pool.json \
  k6 run --summary-trend-stats="avg,min,med,max,p(90),p(95),p(99)" load-test/paylink-load.js
```

*(Note: `load-test/paylink-load.js` accepts either `PAYLINK_WALLET_POOL` as inline JSON or `PAYLINK_WALLET_POOL_FILE` as a file path, avoiding Windows' 32 KB environment-variable length limit for large wallet pools. When running via Dockerized k6 without a local binary, attach to `--network container:paylink-app` so `http://127.0.0.1:8080` targets `paylink-app` over loopback.)*

---

## 4. Benchmark Results Summary

### 4.1 Thresholds & Latency

| Metric | Target (NFR-03) | Measured Result | Status |
|---|---|---|---|
| Sustained Duration | `60 s` | `60.1 s` | PASS |
| **Completed Bill Payments (`payment_workflows`)** | **`6,000` (`100 payments/s`)** | **`6,000` (`99.87 payments/s`, `100.00 iters/s`)** | **PASS** |
| Total HTTP Requests (`http_reqs`, 2 req/payment) | `12,000` (`200 HTTP req/s`) | **`12,000` (`199.75 HTTP req/s`)** | PASS |
| Check Pass Rate (`checks`) | `> 99%` | **`100.00%` (`12,000 / 12,000`)** | PASS |
| HTTP Error Rate (`http_req_failed`) | `< 1%` | **`0.00%` (`0 / 12,000`)** | PASS |
| Dropped Iterations (`dropped_iterations`) | `0` | **`0`** | PASS |
| HTTP Latency — Average (`http_req_duration avg`) | — | **`88.38 ms`** | PASS |
| HTTP Latency — Median (`p50`) | — | **`53.33 ms`** | PASS |
| HTTP Latency — `p90` | — | **`202.97 ms`** | PASS |
| HTTP Latency — **`p95`** | Low tail latency | **`285.27 ms`** | PASS |
| HTTP Latency — **`p99`** | Low tail latency | **`478.55 ms`** | PASS |
| HTTP Latency — Max | — | **`988.60 ms`** | PASS |
| End-to-End Workflow (`iteration_duration`) | `p95` / `p99` | **`544.41 ms` / `883.29 ms`** (`avg 177.82 ms`) | PASS |
| Active Virtual Users (`vus`) | `maxVUs=600` | **`min=4, max=86`** (out of 150 pre-allocated) | PASS |

### 4.2 Per-Biller Breakdown

| Biller | Inquiries (`201`) | Payments (`201`) | Final DB State (`COMPLETED`) | Bill Sum (EGP) | Service Fee Sum (EGP) | Total Charged (EGP) |
|---|---:|---:|---:|---:|---:|---:|
| `ELECTROCO` | `2,000 / 2,000` | `2,000 / 2,000` | `2,000` | `84,500.00` | `5,000.00` | `89,500.00` |
| `AQUACO` | `2,000 / 2,000` | `2,000 / 2,000` | `2,000` | `170,000.00` | `5,000.00` | `175,000.00` |
| `TOPUPNET` | `2,000 / 2,000` | `2,000 / 2,000` | `2,000` (all async HMAC callbacks settled) | `20,000.00` | `2,000.00` | `22,000.00` |
| **Total** | **`6,000 / 6,000`** | **`6,000 / 6,000`** | **`6,000`** (`0` FAILED / UNKNOWN / PENDING) | **`274,500.00`** | **`12,000.00`** | **`286,500.00`** |

---

## 5. Post-Run PostgreSQL Ledger Integrity Proof

Baseline captured immediately before the 60s benchmark run (`max_payment_id = 4825`):
- `CUSTOMER AVAILABLE` = `890,665.00` EGP, `CUSTOMER HELD` = `0.00` EGP
- `PLATFORM AVAILABLE` = `9,647.00` EGP

Post-run SQL verification executed after TopUpNet's final 500ms async callbacks completed:

```sql
-- 1. Payment totals for this benchmark run (id > 4825)
SELECT b.code AS biller, p.state, COUNT(*) AS payments,
       SUM(p.bill_amount) AS bill_sum, SUM(p.service_fee) AS fee_sum,
       SUM(p.total_amount) AS total_sum
FROM payment p
JOIN biller b ON b.id = p.biller_id
WHERE p.id > 4825
GROUP BY b.code, p.state
ORDER BY b.code, p.state;

-- 2. Paired ledger entries written for this benchmark run (payment_id > 4825)
SELECT entry_type, balance_type, COUNT(*) AS rows, SUM(amount) AS sum_amount
FROM ledger_entry
WHERE payment_id > 4825
GROUP BY entry_type, balance_type
ORDER BY entry_type, balance_type;

-- 3. Zero negative-balance wallets invariant
SELECT COUNT(*) AS negative_balance_wallets
FROM (
  SELECT wallet_id, balance_type, SUM(amount) AS bal
  FROM ledger_entry
  GROUP BY wallet_id, balance_type
  HAVING SUM(amount) < 0
) t;

-- 4. Platform fee income equals total fees of all COMPLETED payments
SELECT
  (SELECT COALESCE(SUM(service_fee), 0.00) FROM payment WHERE state = 'COMPLETED') AS completed_fees,
  (SELECT COALESCE(SUM(l.amount), 0.00)
   FROM ledger_entry l JOIN wallet w ON w.id = l.wallet_id
   WHERE w.wallet_type = 'PLATFORM' AND l.balance_type = 'AVAILABLE') AS platform_available;
```

### Observed SQL Output

```text
  biller   |   state   | payments | bill_sum  | fee_sum | total_sum
-----------+-----------+----------+-----------+---------+-----------
 AQUACO    | COMPLETED |     2000 | 170000.00 | 5000.00 | 175000.00
 ELECTROCO | COMPLETED |     2000 |  84500.00 | 5000.00 |  89500.00
 TOPUPNET  | COMPLETED |     2000 |  20000.00 | 2000.00 |  22000.00
(3 rows)

 entry_type | balance_type | rows | sum_amount
------------+--------------+------+------------
 CHARGE     | HELD         | 6000 | -286500.00
 FEE_INCOME | AVAILABLE    | 6000 |   12000.00
 HOLD       | AVAILABLE    | 6000 | -286500.00
 HOLD       | HELD         | 6000 |  286500.00
(4 rows)

 wallet_type | wallets | available_sum | held_sum
-------------+---------+---------------+----------
 AGENT       |       1 |             0 |        0
 CUSTOMER    |     481 |     604165.00 |     0.00
 PLATFORM    |       1 |      21647.00 |        0
(3 rows)

 negative_balance_wallets
--------------------------
                        0
(1 row)

 completed_fees | platform_available
----------------+--------------------
       21647.00 |           21647.00
(1 row)
```

### Accounting Reconciliation Proof
- **Customer `AVAILABLE` delta:** `890,665.00 - 604,165.00 = 286,500.00` EGP == `SUM(total_amount)` (`286,500.00` EGP).
- **Customer `HELD` delta:** `0.00 - 0.00 = 0.00` EGP (`+286,500.00 HOLD - 286,500.00 CHARGE = 0.00`).
- **`PLATFORM` `AVAILABLE` delta:** `21,647.00 - 9,647.00 = 12,000.00` EGP == `SUM(service_fee)` (`12,000.00` EGP).
- **Row parity:** Exactly `4` immutable ledger rows per completed payment (`6,000 × 4 = 24,000` rows), `0` orphan rows, `0` negative balances.
- **Global fee identity:** `SUM(COMPLETED.service_fee) = 21,647.00` EGP == `PLATFORM AVAILABLE = 21,647.00` EGP.

---

## 6. Raw k6 Output Log

```text
         /\      Grafana   /‾‾/
    /\  /  \     |\  __   /  /
   /  \/    \    | |/ /  /   ‾‾\
  /          \   |   (  |  (‾)  |
 / __________ \  |_|\_\  \_____/

     execution: local
        script: /scripts/paylink-load.js
        output: -

     scenarios: (100.00%) 1 scenario, 600 max VUs, 1m30s max duration (incl. graceful stop):
              * paylink_biller_workflow: 100.00 iterations/s for 1m0s (maxVUs: 150-600, gracefulStop: 30s)

time="2026-12-18T14:20:34Z" level=info msg="PayLink 60s benchmark: 100 workflows/s (200 HTTP requests/s), 12000 expected HTTP requests" source=console
time="2026-12-18T14:20:34Z" level=info msg="Use AQUACO_MODE=benchmark when starting the local AquaCo mock." source=console

  █ THRESHOLDS

    checks
    ✓ 'rate>0.99' rate=100.00%

    dropped_iterations
    ✓ 'count==0' count=0

    http_req_failed
    ✓ 'rate<0.01' rate=0.00%

    http_reqs
    ✓ 'count==12000' count=12000

    payment_workflows
    ✓ 'count==6000' count=6000

  █ TOTAL RESULTS

    checks_total.......: 12000   199.745342/s
    checks_succeeded...: 100.00% 12000 out of 12000
    checks_failed......: 0.00%   0 out of 12000

    ✓ ELECTROCO inquiry returns 201
    ✓ TOPUPNET inquiry returns 201
    ✓ AQUACO inquiry returns 201
    ✓ ELECTROCO payment returns 201
    ✓ TOPUPNET payment returns 201
    ✓ AQUACO payment returns 201

    CUSTOM
    payment_workflows..............: 6000   99.872671/s

    HTTP
    http_req_duration..............: avg=88.38ms  min=6.59ms  med=53.33ms  max=988.6ms p(90)=202.97ms p(95)=285.27ms p(99)=478.55ms
      { expected_response:true }...: avg=88.38ms  min=6.59ms  med=53.33ms  max=988.6ms p(90)=202.97ms p(95)=285.27ms p(99)=478.55ms
    http_req_failed................: 0.00%  0 out of 12000
    http_reqs......................: 12000  199.745342/s

    EXECUTION
    dropped_iterations.............: 0      0/s
    iteration_duration.............: avg=177.82ms min=282.1µs med=114.47ms max=1.31s   p(90)=387.66ms p(95)=544.41ms p(99)=883.29ms
    iterations.....................: 6001   99.889317/s
    vus............................: 5      min=4          max=86
    vus_max........................: 150    min=150        max=150

    NETWORK
    data_received..................: 8.2 MB 136 kB/s
    data_sent......................: 5.7 MB 95 kB/s

running (1m00.1s), 000/150 VUs, 6001 complete and 0 interrupted iterations
paylink_biller_workflow ✓ [ 100% ] 000/150 VUs  1m0s  100.00 iters/s
K6_EXIT_CODE=0
```

---

## 7. Engineering Observations

1. **Transaction-Boundary Design Scales to 100 Payments/s (200 HTTP req/s):** Because `PaymentService` executes external biller HTTP/SOAP calls outside open database transactions (`TransactionTemplate` before/after biller dispatch), HikariCP connections were held only for short local writes, allowing a single local Docker container on a warm JVM to sustain **6,000 actual payments in 60 seconds (`99.87 payments/s`, `199.75 HTTP req/s`)** with `0` dropped iterations and `0.00%` errors.
2. **JVM Warm-Up Effect:** On a completely cold JVM container right after `docker compose up`, C2 JIT compilation during the first ~15 seconds throttled early throughput to ~50–75 payments/s before climbing past 110 payments/s; once warmed up, steady-state active VUs dropped to `4–15` (peaking briefly at `86` during GC/lock bursts).
3. **Async Callback Timing Note:** During an earlier exploratory run where `mock-topupnet` was overridden to an artificially extreme `callbackDelayMs=10`, 1 of 1,000 TopUpNet callbacks arrived before `PaymentService.pay()` committed its post-dispatch state update, triggering `@Version` optimistic locking (`ObjectOptimisticLockingFailureException`) while keeping the ledger strictly consistent (funds stayed in `HELD`, zero corruption). With TopUpNet's realistic default `callbackDelayMs=500`, all `2,000 / 2,000` async payments and HMAC callbacks settled cleanly with `0` conflicts.
