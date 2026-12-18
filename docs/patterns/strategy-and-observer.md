# Design Patterns Catalogue — Pattern #1 (Strategy) & Pattern #2 (Observer / Event-Driven)

This document records the refactoring, AI prompt critique, final production code, and repository mapping for **Pattern #1 (Strategy — Fee Calculation)** and **Pattern #2 (Observer / Event-Driven — Notifications)** in PayLink Phase 2.

---

## Pattern #1: Strategy Pattern — Fee Calculation (`com.paylink.fee`)

### 1. Problem Statement
PayLink charges heterogeneous service fees across biller categories (FR-16, NFR-02):
- **Fixed fee** (e.g., Electricity & Water bills): flat `2.50 EGP` regardless of bill amount.
- **Percentage fee with minimum floor** (e.g., Mobile Top-Up): `1.5%` of the bill amount, with a `1.00 EGP` minimum floor and exact 2-decimal `RoundingMode.HALF_UP` precision.
- **Tiered fee** (e.g., Internet bills): `2.00 EGP` when `billAmount <= 200.00 EGP`, and `4.00 EGP` when `billAmount > 200.00 EGP`.
- **Active promotion override:** If an active `Promotion` exists for the target `billerId` on today's `Africa/Cairo` date (`startDate <= today <= endDate`), the service fee is waived to `0.00 EGP` without evaluating normal fee rules.

In our initial TDD Green commit (`deced64`), all three fee formulas lived inside a growing `switch (rule.getFeeType())` block inside `FeeServiceImpl.calculateFee(...)`. Adding a new pricing model (e.g., slabbed progressive fees or capped percentage fees) forced direct edits to `FeeServiceImpl`, violating the Open/Closed Principle (OCP) and mixing fee-rule lookup, promotion overrides, and arithmetic edge cases into a single method.

### 2. Code Before (Actual Commit `deced64`)
Excerpt from `src/main/java/com/paylink/fee/service/FeeServiceImpl.java` at TDD Commit 2 (`deced64`, before Strategy refactoring):

```java
@Override
@Transactional(readOnly = true)
public BigDecimal calculateFee(Long billerId, Long serviceId, BigDecimal billAmount) {
    validateInputs(billerId, serviceId, billAmount);

    LocalDate today = LocalDate.now(clock);
    boolean hasActivePromotion = promotionRepository.findByBillerIdAndActiveTrue(billerId)
            .stream()
            .anyMatch(promotion -> promotion.isValidOn(today));

    if (hasActivePromotion) {
        return ZERO_FEE;
    }

    FeeRule rule = feeRuleRepository
            .findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE)
            .orElseThrow(() -> new IllegalArgumentException(
                    "No active fee rule found for serviceId: " + serviceId));

    // BEFORE: Conditional switch embeds all pricing formulas directly in FeeServiceImpl.
    return switch (rule.getFeeType()) {
        case FIXED -> rule.getFixedAmount().setScale(2, RoundingMode.HALF_UP);
        case PERCENTAGE -> {
            BigDecimal computed = billAmount.multiply(rule.getPercentageRate())
                    .setScale(2, RoundingMode.HALF_UP);
            yield rule.getMinFee() != null
                    ? computed.max(rule.getMinFee()).setScale(2, RoundingMode.HALF_UP)
                    : computed;
        }
        case TIERED -> {
            BigDecimal fee = billAmount.compareTo(rule.getTierThreshold()) <= 0
                    ? rule.getFixedAmount()
                    : rule.getFeeAboveThreshold();
            yield fee.setScale(2, RoundingMode.HALF_UP);
        }
    };
}
```

### 3. AI Refactoring Prompt + AI Answer
- **Prompt:**
  > Refactor `FeeServiceImpl.calculateFee(...)` from an inline `switch (rule.getFeeType())` into the Strategy design pattern (`FeeStrategy` + `FixedFeeStrategy`, `PercentageFeeStrategy`, `TieredFeeStrategy`) for PayLink. Keep promotion overrides (`0.00 EGP` when an active promotion covers today's Cairo date), preserve exact `BigDecimal` arithmetic with `RoundingMode.HALF_UP` (NFR-02), read all parameters from the `FeeRule` entity rather than hardcoded constants, and make strategy registration extensible via Spring dependency injection without modifying `FeeServiceImpl` when a new `FeeType` is added.
- **Summarized AI Answer:**
  - Proposed a `FeeStrategy` interface (`BigDecimal calculate(FeeRule rule, BigDecimal billAmount)`), three strategy classes (`FixedFeeStrategy`, `PercentageFeeStrategy`, `TieredFeeStrategy`), and an intermediate `FeeStrategyFactory` holding a `switch` over `FeeType`.
  - Initial draft computed percentage fees using `billAmount.doubleValue() * rate` before converting back to `BigDecimal`, omitted null checks on `FeeRule` parameters (`fixedAmount`, `percentageRate`, `tierThreshold`, `feeAboveThreshold`), and placed promotion checks inside a wrapper `PromotionalFeeStrategy`.
  - For the Admin Promotion endpoint, the AI also suggested resolving the acting admin's user ID via `principal.getId()` reflection with fallback to `Long.parseLong(authentication.getName())`, and throwing `IllegalArgumentException` when `endDate.isBefore(startDate)`.

### 4. Critical Engineering Critique (What Was Wrong, Unnecessary, or Risky)
1. **Floating-Point Drift Violating NFR-02 (Rejected):** Using `doubleValue()` in `PercentageFeeStrategy` introduces IEEE-754 binary rounding drift on piaster amounts (e.g., `33.33 * 0.015`, `66.67 * 0.015`, `133.33 * 0.015`). We rejected floating-point arithmetic completely and enforced strict `BigDecimal.multiply(...).setScale(2, RoundingMode.HALF_UP)` with `computed.max(rule.getMinFee()).setScale(2, RoundingMode.HALF_UP)`.
2. **Unnecessary Boilerplate `FeeStrategyFactory` with `switch` (Rejected):** Adding a separate `FeeStrategyFactory` containing its own `switch (feeType)` merely moved the OCP violation to another class. Instead, we added `FeeType supportedType()` to `FeeStrategy` and let Spring auto-inject `List<FeeStrategy>` directly into `FeeServiceImpl`, indexing strategies into an `EnumMap<FeeType, FeeStrategy>` at startup (`O(1)` lookup, zero `switch`/`if-else`).
3. **Misplaced Promotion Check Inside Strategies (Rejected):** Embedding `PromotionRepository` inside a strategy couples pure pricing math to database I/O and duplicates waiver logic. Keeping promotion override orchestration once in `FeeServiceImpl.calculateFee(...)` (before loading `FeeRule`) keeps all `FeeStrategy` implementations stateless, pure functions and avoids unnecessary `fee_rule` queries during active promotions.
4. **Missing Defensive Guards on Misconfigured `FeeRule` Rows (Fixed):** The AI omitted null guards on rule columns. We added explicit `IllegalStateException` checks in `FixedFeeStrategy`, `PercentageFeeStrategy`, and `TieredFeeStrategy` so misconfigured DB rows fail fast with diagnostic messages rather than throwing obscure `NullPointerException`s.
5. **Real Security & Error-Mapping Bugs Caught During Coverage Audit (Fixed in Commit `8ff62a0`):**
   - `AdminPromotionController.resolveUserId(...)` reflected on `getId()`, which does not exist on PayLink's `CustomUserDetails` (it exposes `getUserId()`), causing fallback to `Long.parseLong(authentication.getName())` — which silently parsed the admin's Egyptian phone number (e.g., `01012345678` → `1012345678L`) as `user_id` in `audit_log` (wrong actor ID + PostgreSQL FK violation). Fixed by checking `principal instanceof CustomUserDetails` first.
   - `FeeServiceImpl.createPromotion(...)` threw `IllegalArgumentException` on `endDate < startDate`, which `GlobalExceptionHandler` mapped to HTTP `500` instead of `400`. Fixed by throwing `InvalidRequestException` (`400 BAD_REQUEST`).

### 5. Final Code (Current Production Implementation)
Excerpt from `src/main/java/com/paylink/fee/strategy/FeeStrategy.java`:

```java
public interface FeeStrategy {

    FeeType supportedType();

    BigDecimal calculate(FeeRule rule, BigDecimal billAmount);
}
```

Excerpt from `src/main/java/com/paylink/fee/strategy/PercentageFeeStrategy.java`:

```java
@Component
public class PercentageFeeStrategy implements FeeStrategy {

    @Override
    public FeeType supportedType() {
        return FeeType.PERCENTAGE;
    }

    @Override
    public BigDecimal calculate(FeeRule rule, BigDecimal billAmount) {
        if (rule.getPercentageRate() == null) {
            throw new IllegalStateException("percentageRate must not be null for PERCENTAGE fee rule");
        }
        BigDecimal computed = billAmount.multiply(rule.getPercentageRate())
                .setScale(2, RoundingMode.HALF_UP);

        if (rule.getMinFee() != null) {
            return computed.max(rule.getMinFee()).setScale(2, RoundingMode.HALF_UP);
        }
        return computed;
    }
}
```

Excerpt from `src/main/java/com/paylink/fee/service/FeeServiceImpl.java` (auto-wired `EnumMap` dispatch):

```java
this.strategyMap = strategies.stream()
        .collect(Collectors.toMap(
                FeeStrategy::supportedType,
                Function.identity(),
                (a, b) -> a,
                () -> new EnumMap<>(FeeType.class)
        ));
...
FeeRule rule = feeRuleRepository
        .findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE)
        .orElseThrow(() -> new IllegalArgumentException(
                "No active fee rule found for serviceId: " + serviceId));

FeeStrategy strategy = strategyMap.get(rule.getFeeType());
if (strategy == null) {
    throw new IllegalStateException("No FeeStrategy registered for type: " + rule.getFeeType());
}
return strategy.calculate(rule, billAmount);
```

### 6. Repository Folder & Class Mapping (`com.paylink.fee`)

| Role | Class / Artifact | Exact Repository Path |
| :--- | :--- | :--- |
| Strategy Interface | `FeeStrategy` | `src/main/java/com/paylink/fee/strategy/FeeStrategy.java` |
| Concrete Strategy (Fixed) | `FixedFeeStrategy` | `src/main/java/com/paylink/fee/strategy/FixedFeeStrategy.java` |
| Concrete Strategy (Percentage) | `PercentageFeeStrategy` | `src/main/java/com/paylink/fee/strategy/PercentageFeeStrategy.java` |
| Concrete Strategy (Tiered) | `TieredFeeStrategy` | `src/main/java/com/paylink/fee/strategy/TieredFeeStrategy.java` |
| Context / Public Service | `FeeService` / `FeeServiceImpl` | `src/main/java/com/paylink/fee/service/FeeService.java`, `src/main/java/com/paylink/fee/service/FeeServiceImpl.java` |
| Domain Models & Enum | `FeeRule`, `FeeType`, `Promotion` | `src/main/java/com/paylink/fee/model/FeeRule.java`, `FeeType.java`, `Promotion.java` |
| Repositories | `FeeRuleRepository`, `PromotionRepository` | `src/main/java/com/paylink/fee/repository/FeeRuleRepository.java`, `PromotionRepository.java` |
| Admin REST Controller & DTOs | `AdminPromotionController`, `CreatePromotionRequest`, `PromotionResponse` | `src/main/java/com/paylink/fee/controller/AdminPromotionController.java`, `src/main/java/com/paylink/fee/dto/` |
| Unit & Security Tests | `FeeServiceTest`, `AdminPromotionControllerTest`, `AdminPromotionControllerSecurityTest` | `src/test/java/com/paylink/FeeServiceTest.java`, `src/test/java/com/paylink/AdminPromotionControllerTest.java`, `src/test/java/com/paylink/fee/controller/AdminPromotionControllerSecurityTest.java` |

---

## Pattern #2: Observer / Event-Driven Pattern — Notifications (`com.paylink.notification` & `com.paylink.common.event`)

### 1. Problem Statement
Whenever a bill payment reaches a customer-visible state (`COMPLETED`, `FAILED`, or `UNKNOWN`), PayLink must deliver bilingual (`EN`/`AR`) receipts across both **SMS** and **Push** channels containing biller name, payment reference, `billAmount`, `serviceFee`, `totalAmount`, and failure/refund details (FR-22, FR-23).

If `PaymentService` directly injects and calls `SmsSender` and `PushSender` inside its `@Transactional` payment completion flow:
1. **Hard Case #5 / NFR-05 Violation:** An SMS gateway outage throws an exception inside the payment transaction, rolling back an already-succeeded biller payment or returning HTTP `500` to the customer.
2. **Tight Cross-Module Coupling:** `payment` becomes directly dependent on `notification` channel implementations, templates, and retry mechanics; adding a new channel (e.g., `EmailSender`) or evolving notifications to an asynchronous broker requires modifying `PaymentService`.

### 2. Code Before (Captured in `docs/patterns/observer-before-snippet.md`)
Actual pre-pattern tight coupling documented in `docs/patterns/observer-before-snippet.md`:

```java
// BEFORE: Tightly coupled — PaymentService directly depends on SMS & Push gateways.
@Service
@RequiredArgsConstructor
public class TightlyCoupledPaymentServiceExample {

    private final PaymentRepository paymentRepository;
    private final WalletService walletService;
    private final SmsSender smsSender;     // Direct coupling to SMS delivery
    private final PushSender pushSender;   // Direct coupling to Push delivery

    @Transactional
    public Payment completePayment(Payment payment, Customer customer) {
        walletService.captureHold(
                payment.getFundingWalletId(),
                payment.getId(),
                customer.getId(),
                payment.getTotalAmount(),
                payment.getServiceFee(),
                "Capture payment " + payment.getReference()
        );
        payment.setState(PaymentStatus.COMPLETED);
        paymentRepository.save(payment);

        // PROBLEM 1 (NFR-05 / Hard Case #5): If SmsSender throws an outage exception here,
        // the surrounding @Transactional payment rolls back even though the biller already succeeded!
        smsSender.send(buildSms(payment, customer));

        // PROBLEM 2 (OCP / Modularity): Adding a new channel or changing templates
        // forces edits to PaymentService and pulls notification dependencies into payment/.
        pushSender.send(buildPush(payment, customer));

        return payment;
    }
}
```

### 3. AI Refactoring Prompt + AI Answer
- **Prompt:**
  > Decouple customer notifications from `PaymentService` using the Observer / Event-Driven pattern. Introduce a `DomainEventPublisher` abstraction with immutable payment outcome events (`PaymentCompletedEvent`, `PaymentFailedEvent`, `PaymentUnknownEvent`), evolve transport from in-process Spring events to Apache Kafka (`paylink.payment-events`) with post-commit publishing so rolled-back payments never emit notifications, isolate SMS and Push channel failures so an SMS outage never blocks Push or rolls back a payment (Hard Case #5), and schedule progressive retries (`30s`, `120s`, `600s` → `UNDELIVERED`) driven by `ConfigurationService`.
- **Summarized AI Answer:**
  - Proposed publishing `Payment` JPA entities directly with `@EventListener` and later `KafkaTemplate.send(...)` synchronously inside `PaymentService`.
  - Suggested a single `try/catch` wrapping both `smsSender.send(...)` and `pushSender.send(...)` together inside `NotificationService`, and hardcoded retry delays (`30`, `120`, `600`) as a `private static final int[]` constant.

### 4. Critical Engineering Critique (What Was Wrong, Unnecessary, or Risky)
1. **Pre-Commit Event Publishing Risking Phantom Notifications (Rejected):** Calling `kafkaTemplate.send(...)` or plain `@EventListener` directly inside an open `@Transactional` method fires notifications *before* PostgreSQL commits. If a subsequent flush or constraint check rolls back the payment, customers receive fake "Payment Completed" SMS messages. We fixed this in **both** transports:
   - In-process observer (`NotificationService`): `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)` with `@Transactional(propagation = Propagation.REQUIRES_NEW)`.
   - Broker publisher (`KafkaEventPublisher`): registers a `TransactionSynchronizationManager` `afterCommit()` callback so Kafka receives the message **only** after the database transaction commits (verified by `KafkaEventPublisherTest.rolledBackTransactionDoesNotPublishPaymentEvent()`).
2. **Publishing JPA Entities Instead of Immutable Event DTOs (Rejected):** Serializing the JPA `Payment` entity over Kafka exposes internal schema columns, triggers `LazyInitializationException` outside the Hibernate session, and couples `notification` to `com.paylink.payment.model`. We replaced it with immutable Java records in `com.paylink.common.event` (`PaymentCompletedEvent`, `PaymentFailedEvent`, `PaymentUnknownEvent`, and wire DTO `PaymentNotificationEvent`), achieving **zero** `com.paylink.payment.*` imports inside `NotificationService` (asserted via reflection in `NotificationServiceTest`).
3. **Single `try/catch` Breaking Per-Channel Isolation (Rejected):** Wrapping SMS and Push inside one `try/catch` caused an SMS outage to skip Push delivery. We moved exception isolation inside the per-channel loop (`dispatchPaymentChannels` + `attemptInitialDelivery`) so an SMS failure marks only the SMS row `PENDING` with `nextRetryAt = now + 30s` while Push delivers immediately (`DELIVERED`) in the same flow.
4. **Hardcoded Retry Intervals Violating Section 2.6 Config Rules (Rejected):** Hardcoding `{30, 120, 600}` violates PayLink's rule against magic numbers. `NotificationService` dynamically reads `NOTIFICATION_MAX_RETRIES` (`3`) and `NOTIFICATION_RETRY_SECONDS` (`30,120,600`) from `ConfigurationService`, and accepts an injected `Clock` for deterministic backoff testing.
5. **Broker Failure Must Not Undo Committed Payments (Fixed):** In `KafkaEventPublisher.sendToKafka(...)`, both synchronous runtime exceptions and async `CompletableFuture` failures are caught and logged after commit rather than propagated into the caller.

### 5. Final Code (Current Production Implementation)
Excerpt from `src/main/java/com/paylink/common/event/KafkaEventPublisher.java` (post-commit broker publication):

```java
private void publishAfterCommit(PaymentNotificationEvent event) {
    Runnable send = () -> sendToKafka(event);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                send.run();
            }
        });
    } else {
        send.run();
    }
}
```

Excerpt from `src/main/java/com/paylink/notification/messaging/NotificationKafkaListener.java`:

```java
@KafkaListener(topics = KafkaTopics.PAYMENT_EVENTS, groupId = "paylink-notifications")
public void consume(PaymentNotificationEvent event) {
    if (event == null) {
        log.warn("Ignoring empty payment notification event");
        return;
    }
    try {
        switch (event.eventType()) {
            case PaymentNotificationEvent.PAYMENT_COMPLETED -> notificationService.onPaymentCompleted(event);
            case PaymentNotificationEvent.PAYMENT_FAILED -> notificationService.onPaymentFailed(event);
            case PaymentNotificationEvent.PAYMENT_UNKNOWN -> notificationService.onPaymentUnknown(event);
            default -> log.warn("Ignoring unsupported payment notification event type={} ref={}",
                    event.eventType(), event.paymentRef());
        }
    } catch (RuntimeException ex) {
        log.error("Could not process payment notification event type={} ref={}",
                event.eventType(), event.paymentRef(), ex);
        throw ex;
    }
}
```

Excerpt from `src/main/java/com/paylink/notification/service/NotificationService.java` (per-channel isolation & config-driven retry scheduling):

```java
private void dispatchPaymentChannels(
        Long userId, String messageType, String message, PreferredLanguage language) {
    for (Channel channel : PAYMENT_EVENT_CHANNELS) {
        try {
            Notification notification = Notification.builder()
                    .userId(userId)
                    .channel(channel)
                    .messageType(messageType)
                    .message(message)
                    .language(language)
                    .status(DeliveryStatus.PENDING)
                    .retryCount(0)
                    .createdAt(clock.instant())
                    .build();
            notification = notificationRepository.save(notification);
            attemptInitialDelivery(notification);
        } catch (Exception ex) {
            log.error("Notification dispatch isolated failure for userId={} channel={} type={}: {}",
                    userId, channel, messageType, ex.getMessage(), ex);
        }
    }
}
```

### 6. Repository Folder & Class Mapping (`com.paylink.notification` & `com.paylink.common.event`)

| Role | Class / Artifact | Exact Repository Path |
| :--- | :--- | :--- |
| Subject / Publisher Abstraction | `DomainEventPublisher` | `src/main/java/com/paylink/common/event/DomainEventPublisher.java` |
| Step 1 In-Process Publisher | `SpringEventPublisher` | `src/main/java/com/paylink/common/event/SpringEventPublisher.java` |
| Step 2 Kafka Post-Commit Publisher | `KafkaEventPublisher` | `src/main/java/com/paylink/common/event/KafkaEventPublisher.java` |
| Immutable Event Records | `PaymentCompletedEvent`, `PaymentFailedEvent`, `PaymentUnknownEvent`, `PaymentNotificationEvent` | `src/main/java/com/paylink/common/event/` |
| Kafka Topic Provisioning | `KafkaTopics`, `KafkaTopicConfiguration` | `src/main/java/com/paylink/common/kafka/KafkaTopics.java`, `KafkaTopicConfiguration.java` |
| Kafka Consumer (Observer) | `NotificationKafkaListener` | `src/main/java/com/paylink/notification/messaging/NotificationKafkaListener.java` |
| Notification Observer & Retry Scheduler | `NotificationService` | `src/main/java/com/paylink/notification/service/NotificationService.java` |
| Channel Senders | `ChannelSender`, `SmsSender`, `PushSender`, `EmailSender` | `src/main/java/com/paylink/notification/sender/` |
| Domain Model, Enums & Repository | `Notification`, `Channel`, `DeliveryStatus`, `NotificationRepository` | `src/main/java/com/paylink/notification/model/`, `src/main/java/com/paylink/notification/repository/NotificationRepository.java` |
| Customer Receipts API & DTO | `NotificationController`, `NotificationResponse` | `src/main/java/com/paylink/notification/controller/NotificationController.java`, `src/main/java/com/paylink/notification/dto/NotificationResponse.java` |
| Code-Before Archive | `observer-before-snippet.md` | `docs/patterns/observer-before-snippet.md` |
| Unit, Security & Hard Case #5 Tests | `NotificationServiceTest`, `NotificationKafkaListenerTest`, `NotificationControllerSecurityTest`, `HardCase5NotificationKafkaIntegrationTest`, `KafkaEventPublisherTest` | `src/test/java/com/paylink/notification/`, `src/test/java/com/paylink/common/event/KafkaEventPublisherTest.java` |
