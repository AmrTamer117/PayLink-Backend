# Quality Analysis: Performance, Availability, Modifiability

PayLink is a Spring Boot modular monolith on PostgreSQL 16 with Apache Kafka for notifications. This page maps three quality attributes to the implemented mechanisms and names their known limits.

## Performance

| Mechanism | Evidence in code | Effect |
|---|---|---|
| Pessimistic row-level locking | `WalletRepository.findByIdForUpdate` / `findByUserIdForUpdate` (`PESSIMISTIC_WRITE`), used by `WalletService.holdFunds`, `captureHold`, `releaseHold` | Serialises check-then-insert per wallet; `HardCase4ConcurrencyTest` shows exactly one of two concurrent holds succeeds |
| Short transactions | `PaymentService.pay` runs three phases; the biller call happens outside any DB transaction | No connection is held during the `BILLER_TIMEOUT_SECONDS` (10 s) wait |
| Indexes (`V1__init.sql`) | `idx_ledger_wallet_bucket (wallet_id, balance_type)`, `idx_payment_state_retry (state, next_retry_at)`, `idx_payment_customer_created`, `uk_idempotency_customer_key` | Balance `SUM`, retry polling, history and idempotency lookups avoid full scans |
| Async Kafka offloading | `KafkaEventPublisher` sends `PaymentNotificationEvent` to `paylink.payment-events` in `afterCommit`; `NotificationKafkaListener` consumes it | SMS/email latency stays off the payment path |

**Limits:** balances are `SUM`s over `ledger_entry`, so reads grow with history; a periodic balance snapshot would cap that cost. `captureHold` also locks the single PLATFORM wallet row (fee income), which serialises all captures. Lock order is always funding wallet first, then PLATFORM, which avoids deadlocks. Topics have one partition, so consumers cannot scale horizontally yet.

## Availability

- **Stateless JWT:** `SecurityConfig` sets `SessionCreationPolicy.STATELESS`; `JwtAuthenticationFilter` validates 15-minute tokens, so any instance serves any request and no session store exists. Tokens cannot be revoked before expiry.
- **Biller fault isolation:** `BillerGatewayService` maps timeouts and errors to `BillerResult.TIMEOUT`. The payment moves to `UNKNOWN`, funds stay `HELD`, and `UnknownPaymentRetryScheduler` re-queries at `UNKNOWN_RETRY_MINUTES` (1, 5, 15). One failing biller never blocks the others, and no funds are released prematurely.
- **Broker buffering:** events persist in the topic until `paylink-notifications` consumes them. `KafkaEventPublisher.sendToKafka` swallows broker errors after commit, so an outage cannot undo a payment, and `NotificationService` retries failed channels per `NOTIFICATION_RETRY_SECONDS`.

**Limits:** no transactional outbox (a crash between commit and send loses the event), single-node Kafka, and `paylink.payment-events.dlq` is provisioned but not wired. Idempotency uses JVM-local lock stripes; `uk_idempotency_customer_key` is the multi-instance backstop.

## Modifiability

- **Modular monolith:** top-level packages (`wallet`, `payment`, `biller`, `fee`, `integration`, `notification`, `reconciliation`, `authentication`) own their entities and repositories. Cross-module links are ID columns plus service calls such as `CatalogService` and `WalletService` (see ADR-003). `DomainEventPublisher` hides the transport: `KafkaEventPublisher` or `SpringEventPublisher`, selected by `paylink.notifications.kafka.enabled`.
- **`configuration` table:** `ConfigurationService` reads 11 seeded keys (`DAILY_LIMIT_BASIC`, `SINGLE_PAYMENT_MAX`, `BILLER_TIMEOUT_SECONDS`, `UNKNOWN_RETRY_MINUTES`, and others) on each call. Limits and retry schedules change with an `UPDATE`, without redeploying.
- **Plug-and-play adapters:** `BillerAdapterFactory` collects every `BillerAdapter` bean by `billerCode()`. A new biller needs one adapter class and one `biller` row; `HardCase8PlugAndPlayBillerTest` adds `GasCoAdapter` without touching core code. `FeeStrategy` implementations (`FixedFeeStrategy`, `PercentageFeeStrategy`, `TieredFeeStrategy`) follow the same pattern.

**Limits:** `CatalogService` still returns `Biller` and `BillerService` entities to `payment` and `reconciliation`, and `BillerGatewayService` injects `BillerRepository` directly.
