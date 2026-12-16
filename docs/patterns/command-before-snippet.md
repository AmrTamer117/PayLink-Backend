# Pattern #6 (Command) — Code Before (Inline Retry Loop Branching)

> **NON-PRODUCTION EXAMPLE ONLY.** This snippet illustrates the tightly coupled *before* design for Pattern #6 (Command) in the final report. Do not embed confirm/refuse/refund branching directly inside any production scheduler loop.

## Code Before (Monolithic Scheduler Loop With Inline Outcome Branching)

```java
// BEFORE: Scheduler invoker directly owns biller querying, state transitions,
// wallet capture/release, retry math, and notification dispatch inside one loop.
@Component
@RequiredArgsConstructor
public class MonolithicUnknownRetryLoopExample {

    private final PaymentRepository paymentRepository;
    private final PaymentTransitionService transitionService;
    private final WalletService walletService;
    private final BillerGatewayService billerGatewayService;
    private final DomainEventPublisher eventPublisher;

    @Scheduled(fixedDelay = 15000)
    public void pollAndResolveUnknownPayments() {
        List<Payment> duePayments = paymentRepository.findDueUnknownPayments(
                PaymentStatus.UNKNOWN, 3, Instant.now()
        );

        for (Payment payment : duePayments) {
            // PROBLEM 1 (SRP / Coupling): Scheduler directly branches on biller responses,
            // mutates wallet holds, drives state transitions, and publishes events inline.
            BillerPaymentResponse resp = billerGatewayService.queryStatus(
                    resolveBillerCode(payment), payment.getReference()
            );

            if (resp.result() == BillerResult.SUCCESS) {
                walletService.captureHold(
                        payment.getFundingWalletId(), payment.getId(), payment.getCustomerId(),
                        payment.getTotalAmount(), payment.getServiceFee(), "Capture on retry"
                );
                transitionService.transition(payment, PaymentStatus.COMPLETED, "Confirmed");
                eventPublisher.publish(buildCompletedEvent(payment));
            } else if (resp.result() == BillerResult.FAILED) {
                transitionService.transition(payment, PaymentStatus.FAILED, resp.failureReason());
                walletService.releaseHold(
                        payment.getFundingWalletId(), payment.getId(), payment.getCustomerId(),
                        payment.getTotalAmount(), "Release on refusal"
                );
                transitionService.transition(payment, PaymentStatus.REFUNDED, "Refunded");
                eventPublisher.publish(buildFailedEvent(payment));
            } else {
                // PROBLEM 2 (Hardcoded/Stacked Delays & Testability): Inline retry logic
                // mixes scheduling concerns with per-payment retry execution, cannot be
                // queued, audited, or unit-tested independently as a command object.
                int nextCount = payment.getUnknownRetryCount() + 1;
                payment.setUnknownRetryCount(nextCount);
                payment.setNextRetryAt(nextCount < 3 ? Instant.now().plusSeconds(300) : null);
                paymentRepository.save(payment);
            }
        }
    }
}
```

## Why We Replaced It With the Command Pattern (`PaymentCommand`)
- **`PaymentCommand`** defines a single uniform `execute()` contract so invokers execute payment operations polymorphically without knowing outcome-handling details.
- **`RetryUnknownPaymentCommand`** encapsulates all retry logic for one `UNKNOWN` payment: querying `BillerGatewayService.queryStatus(...)`, branching on confirm (`UNKNOWN -> COMPLETED` + single capture + `PaymentCompletedEvent`), refuse (`UNKNOWN -> FAILED -> REFUNDED` + single release + `PaymentFailedEvent`), or inconclusive (increment `unknownRetryCount`, schedule next absolute offset `unknownSince + UNKNOWN_RETRY_MINUTES[i]`, and never auto-refund when exhausted).
- **`UnknownPaymentRetryScheduler`** acts purely as the invoker: it loads due `UNKNOWN` payments using `Clock` and `ConfigurationService.UNKNOWN_RETRY_MINUTES`, instantiates `RetryUnknownPaymentCommand`, and calls `execute()`.
