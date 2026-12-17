# Pattern #2 (Observer) — Code Before (Tight Coupling)

> **NON-PRODUCTION EXAMPLE ONLY.** This snippet illustrates the tightly coupled *before* design that the Observer pattern replaces. Do not place direct notification sender calls in any production payment service.

## Code Before (Payment Service Coupled Directly to Notification Channels)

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

        // PROBLEM 2 (OCP / Modularity): Adding a new channel (e.g., Email or Webhook) or changing
        // templates forces edits to PaymentService and pulls notification dependencies into payment/.
        pushSender.send(buildPush(payment, customer));

        return payment;
    }
}
```

## Why We Replaced It With the Observer Pattern
- `PaymentService` publishes immutable domain events (`PaymentCompletedEvent`, `PaymentFailedEvent`, `PaymentUnknownEvent`) through `DomainEventPublisher` (`SpringEventPublisher` in Phase 2).
- `NotificationService` observes those events via `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` in an isolated `REQUIRES_NEW` transaction, catching channel failures and scheduling up to `NOTIFICATION_MAX_RETRIES` retries (`30s`, `120s`, `600s`) without ever affecting or rolling back the committed payment.
