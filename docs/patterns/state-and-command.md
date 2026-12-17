# Design Patterns Catalogue — Pattern #5 (State) & Pattern #6 (Command)

This document records the refactoring, AI prompt and answer critique, final production
implementation, and repository mapping for **Pattern #5 (State — Payment Lifecycle)**
and **Pattern #6 (Command — UNKNOWN Payment Retry)**.

---

## Pattern #5: State Pattern — Payment Lifecycle (`com.paylink.payment.state`)

### 1. Problem

PayLink payments move through the lifecycle below:

`INITIATED -> FUNDS_HELD -> SENT_TO_BILLER -> COMPLETED|FAILED|UNKNOWN`

An `UNKNOWN` payment may later become `COMPLETED` or `FAILED`. A `FAILED` payment
moves to `REFUNDED`, while `COMPLETED`, `REFUNDED`, and `REJECTED` are terminal.
Callbacks, scheduled retries, reconciliation, refunds, and internal services must
not bypass these rules.

The original transition check used a central `switch` on the current
`PaymentStatus`:

```java
private boolean isAllowedTransition(PaymentStatus currentState, PaymentStatus targetState) {
    return switch (currentState) {
        case INITIATED -> targetState == PaymentStatus.FUNDS_HELD
                || targetState == PaymentStatus.REJECTED;
        case FUNDS_HELD -> targetState == PaymentStatus.SENT_TO_BILLER;
        case SENT_TO_BILLER -> targetState == PaymentStatus.COMPLETED
                || targetState == PaymentStatus.FAILED
                || targetState == PaymentStatus.UNKNOWN;
        case UNKNOWN -> targetState == PaymentStatus.COMPLETED
                || targetState == PaymentStatus.FAILED;
        case FAILED -> targetState == PaymentStatus.REFUNDED;
        case COMPLETED, REFUNDED, REJECTED -> false;
    };
}
```

This is the correct rule set only while every caller remembers to invoke the
validator. It does not make the lifecycle a first-class domain concept:

- state-specific rules are isolated in one growing conditional;
- adding a state requires editing the central switch;
- it is easy for another service to update `Payment.state` directly;
- rejected transitions do not consistently produce transition/audit records;
- the same state test coverage can diverge from production callers.

### 2. Code Before

The complete before excerpt is stored at
[`docs/pattern5-code-before.txt`](../pattern5-code-before.txt). It used the central
`isAllowedTransition(...)` switch shown above. The service updated the entity only
after the boolean check, but the transition rule remained distributed between this
method and whatever code called it.

### 3. AI Prompt and Answer

- **Prompt:**
  > Refactor PayLink's payment lifecycle from a central `switch` on
  > `PaymentStatus` into the State design pattern. Preserve the exact allowed
  > transitions, return a `409 INVALID_STATE_TRANSITION` for illegal transitions,
  > reject every departure from terminal states, and keep wallet capture/release,
  > notifications, audit logging, and transaction control in application services
  > rather than inside state objects. Record every successful transition and every
  > rejected request.
- **Summarized AI answer:**
  - Proposed `PaymentState` as an abstract state, concrete classes for each
    non-terminal state, `TerminalState` for final states, and `from(status)`
    factory lookup.
  - Each concrete state was to implement `transitionTo(targetState)` and use
    `next(targetState)` or `reject(targetState)`.
  - A `PaymentTransitionService` was proposed as the transactional context that
    resolves the current state, invokes `transitionTo(...)`, saves the entity,
    writes `PaymentTransition`, and records audit information.
  - The state objects were not to perform wallet or event side effects.

### 4. Engineering Critique

1. **State logic must be owned by the state, not copied back into a service**
   (implemented). `PaymentTransitionService` contains no duplicate state matrix.
   It asks `PaymentState.from(currentState).transitionTo(targetState)` to decide
   the result.
2. **A switch-based factory is only acceptable when it is the object-construction
   boundary** (implemented). `PaymentState.from(...)` uses an immutable map from
   `PaymentStatus` to state factories. It centralizes construction; it does not
   contain the transition rules.
3. **Terminal behavior must be explicit** (implemented). `TerminalState` rejects
   every outgoing transition and validates that its status is truly terminal.
4. **Rejected transitions must remain observable** (implemented).
   `PaymentTransitionService` catches `InvalidStateTransitionException`, writes
   a rejected-transition audit record, and returns HTTP `409` without mutating or
   saving the payment.
5. **State objects must not own financial side effects** (implemented).
   `PaymentState` only returns the next state or rejects the transition. Capture,
   release, event publication, persistence, and audit operations remain in
   `PaymentService` and `PaymentTransitionService`.
6. **The state registry must stay aligned with the enum** (remaining maintenance
   requirement). `PaymentState.STATES` currently covers every
   `PaymentStatus` value. A future enum addition should require a compile-time or
   startup test; otherwise `from(...)` should fail fast rather than silently
   allowing an unknown state.

### 5. Final Code

`PaymentState` defines the state contract and factory:

```java
public abstract class PaymentState {

    private static final Map<PaymentStatus, Supplier<PaymentState>> STATES = Map.of(
            PaymentStatus.INITIATED, Initiated::new,
            PaymentStatus.FUNDS_HELD, FundsHeld::new,
            PaymentStatus.SENT_TO_BILLER, SentToBiller::new,
            PaymentStatus.UNKNOWN, Unknown::new,
            PaymentStatus.FAILED, Failed::new,
            PaymentStatus.COMPLETED, () -> new TerminalState(PaymentStatus.COMPLETED),
            PaymentStatus.REJECTED, () -> new TerminalState(PaymentStatus.REJECTED),
            PaymentStatus.REFUNDED, () -> new TerminalState(PaymentStatus.REFUNDED));

    public abstract PaymentStatus status();

    public abstract PaymentState transitionTo(PaymentStatus targetState);

    public static PaymentState from(PaymentStatus status) {
        Supplier<PaymentState> stateFactory = STATES.get(status);
        if (stateFactory == null) {
            throw new IllegalArgumentException("Unsupported payment state: " + status);
        }
        return stateFactory.get();
    }
}
```

Representative concrete states:

```java
public final class SentToBiller extends PaymentState {
    @Override
    public PaymentStatus status() {
        return PaymentStatus.SENT_TO_BILLER;
    }

    @Override
    public PaymentState transitionTo(PaymentStatus targetState) {
        if (targetState == PaymentStatus.COMPLETED
                || targetState == PaymentStatus.FAILED
                || targetState == PaymentStatus.UNKNOWN) {
            return next(targetState);
        }
        return reject(targetState);
    }
}
```

```java
public final class Unknown extends PaymentState {
    @Override
    public PaymentStatus status() {
        return PaymentStatus.UNKNOWN;
    }

    @Override
    public PaymentState transitionTo(PaymentStatus targetState) {
        if (targetState == PaymentStatus.COMPLETED
                || targetState == PaymentStatus.FAILED) {
            return next(targetState);
        }
        return reject(targetState);
    }
}
```

`PaymentTransitionService` is the transactional context:

```java
PaymentStatus currentState = payment.getState();
PaymentState nextState = PaymentState.from(currentState).transitionTo(targetState);

payment.setState(nextState.status());
Payment savedPayment = paymentRepository.save(payment);
PaymentTransition transition = PaymentTransition.builder()
        .payment(savedPayment)
        .fromState(currentState)
        .toState(nextState.status())
        .event("PAYMENT_STATE_TRANSITION")
        .reason(limit(reason))
        .billerResponse(billerResponse)
        .transitionedAt(Instant.now())
        .build();
savedPayment.getTransitions().add(transition);
transitionRepository.save(transition);
```

Illegal transitions are caught and converted into a `409` audit-backed
`InvalidStateTransitionException`; no repository save or transition record is
created for a rejected request.

### 6. Repository Mapping

| Role | Repository class/artifact | Path |
| :--- | :--- | :--- |
| State abstract class/factory | `PaymentState` | `src/main/java/com/paylink/payment/state/PaymentState.java` |
| Concrete states | `Initiated`, `FundsHeld`, `SentToBiller`, `Unknown`, `Failed` | `src/main/java/com/paylink/payment/state/` |
| Terminal state | `TerminalState` | `src/main/java/com/paylink/payment/state/TerminalState.java` |
| Transactional transition context | `PaymentTransitionService` | `src/main/java/com/paylink/payment/service/PaymentTransitionService.java` |
| Payment status enum | `PaymentStatus` | `src/main/java/com/paylink/payment/model/PaymentStatus.java` |
| Transition audit entity | `PaymentTransition` | `src/main/java/com/paylink/payment/model/PaymentTransition.java` |
| State-machine tests | `PaymentStateMachineTest` | `src/test/java/com/paylink/payment/PaymentStateMachineTest.java` |

---

## Pattern #6: Command Pattern — UNKNOWN Payment Retry (`com.paylink.payment.command`)

### 1. Problem

When a payment becomes `UNKNOWN`, PayLink retries the biller at configured offsets
(`1`, `5`, and `15` minutes in the documented scenario). Each retry may:

- confirm success and complete the payment;
- return a definitive refusal and move `UNKNOWN -> FAILED -> REFUNDED`;
- remain inconclusive and increment retry count while scheduling the next offset;
- exhaust the retry budget and remain `UNKNOWN` for nightly reconciliation.

An inline scheduler loop that owns biller querying, state transitions, wallet
capture/release, event publishing, and retry math is difficult to test and
violates SRP. It also risks duplicated financial effects if a second scheduler
tick or direct retry call executes for a payment that already resolved.

### 2. Code Before

The non-production before excerpt is stored in
[`docs/patterns/command-before-snippet.md`](command-before-snippet.md). It illustrates
a monolithic scheduler that:

```java
BillerPaymentResponse resp = billerGatewayService.queryStatus(
        resolveBillerCode(payment), payment.getReference());

if (resp.result() == BillerResult.SUCCESS) {
    walletService.captureHold(...);
    transitionService.transition(payment, PaymentStatus.COMPLETED, "Confirmed");
    eventPublisher.publish(buildCompletedEvent(payment));
} else if (resp.result() == BillerResult.FAILED) {
    transitionService.transition(payment, PaymentStatus.FAILED, resp.failureReason());
    walletService.releaseHold(...);
    transitionService.transition(payment, PaymentStatus.REFUNDED, "Refunded");
    eventPublisher.publish(buildFailedEvent(payment));
} else {
    payment.setUnknownRetryCount(payment.getUnknownRetryCount() + 1);
    payment.setNextRetryAt(...); // inline and likely hardcoded
    paymentRepository.save(payment);
}
```

This design gives the scheduler both invoker and executor responsibilities and
duplicates outcome and financial logic that is better guarded in one
transactional payment-resolution service.

### 3. AI Prompt and Answer

- **Prompt:**
  > Refactor the UNKNOWN-payment retry scheduler into the Command pattern. Use a
  > uniform `PaymentCommand.execute()` contract and a concrete
  > `RetryUnknownPaymentCommand` for one payment reference. The invoker should only
  > load due UNKNOWN payments and execute commands. Confirm/failed/inconclusive
  > behavior must preserve exact state transitions, wallet actions, event
  > publication, and idempotency. Retry offsets must come from configuration and
  > be scheduled relative to `unknownSince`, never hardcoded in the scheduler.
  > Exhausted retries must leave funds held and leave the payment UNKNOWN.
- **Summarized AI answer:**
  - Proposed `PaymentCommand { void execute(); }`.
  - Proposed `RetryUnknownPaymentCommand` containing biller lookup, status query,
    confirm/refusal/inconclusive classification, and delegation to
    `PaymentService`.
  - Proposed `UnknownPaymentRetryScheduler` as an invoker that finds due payments
    and instantiates/executes one command per reference.
  - A first-pass answer risked retaining scheduler-owned outcome branching and
    hardcoded retry delays. The implementation was corrected to delegate outcome
    side effects to the locked/transactional `PaymentService` hooks.

### 4. Engineering Critique

1. **The invoker must not branch on biller outcomes** (fixed). The scheduler loads
   due payments and calls `execute()`; `RetryUnknownPaymentCommand` owns the
   outcome classification.
2. **The command should operate on a reference, not a stale entity** (fixed).
   The command reloads the payment by reference in a fresh execution. The
   `UNKNOWN` guard prevents work after a payment has already resolved.
3. **Retry offsets must remain configurable** (fixed). The scheduler and command
   read `ConfigurationService.UNKNOWN_RETRY_MINUTES`; there is no fixed
   `{1, 5, 15}` array or `300`-second magic delay in the command.
4. **Absolute offsets prevent retry drift** (fixed). `recordInconclusiveUnknownRetry`
   schedules `unknownSince + retryOffsets[index]`, rather than accumulating
   delays from the wall clock of each polling tick.
5. **Transient outages are not definitive refusals** (fixed). The command treats
   `TIMEOUT`, `ACCEPTED`, `SERVICE_UNAVAILABLE`, biller timeout/error codes, and
   transient HTTP `5xx` codes as inconclusive. Only a definitive
   `BillerResult.FAILED` causes refusal/refund handling.
6. **Exhaustion must never auto-refund** (fixed). When the retry count reaches the
   configured maximum, `nextRetryAt` is cleared and the payment remains
   `UNKNOWN` with held funds for reconciliation.
7. **Command failures must not stop the batch** (fixed). The scheduler catches
   `RuntimeException` around one command, logs the payment reference and
   continues to the remaining due payments.
8. **The command must not duplicate financial effects** (fixed). Confirm/refuse
   execution delegates to `resolveFromCallbackOrRecon(...)`, whose per-reference
   lock and terminal-state guard make callback, reconciliation, and retry
   resolutions converge on one idempotent path.

### 5. Final Code

Uniform command contract:

```java
public interface PaymentCommand {
    void execute();
}
```

Scheduler invoker:

```java
int maxRetries = retryOffsets.size();
List<Payment> duePayments = paymentRepository.findDueUnknownPayments(
        PaymentStatus.UNKNOWN, maxRetries, clock.instant());

for (Payment payment : duePayments) {
    PaymentCommand command = createRetryCommand(payment.getReference());
    try {
        command.execute();
    } catch (RuntimeException ex) {
        log.error("Failed executing RetryUnknownPaymentCommand for payment ref={}: {}",
                payment.getReference(), ex.getMessage(), ex);
    }
}
```

Concrete command outcome handling:

```java
@Override
public void execute() {
    Payment payment = paymentRepository.findByReference(paymentReference).orElse(null);
    if (payment == null || payment.getState() != PaymentStatus.UNKNOWN) {
        return;
    }

    BillerPaymentResponse response =
            queryBillerSafely(biller.getCode(), payment.getReference());

    if (response != null && response.result() == BillerResult.SUCCESS) {
        paymentService.resolveFromCallbackOrRecon(
                payment.getReference(), BillerResult.SUCCESS,
                "Payment confirmed by " + biller.getCode(),
                response.billerReference(), response.sanitizedRawResponse());
        return;
    }

    if (isDefinitiveRefusal(response)) {
        paymentService.resolveFromCallbackOrRecon(
                payment.getReference(), BillerResult.FAILED,
                response.failureReason(), response.billerReference(),
                response.sanitizedRawResponse());
        return;
    }

    paymentService.recordInconclusiveUnknownRetry(
            payment.getReference(), retryOffsets,
            response != null ? response.sanitizedRawResponse() : null);
}
```

The final state-changing, wallet, and event behavior is implemented inside
`PaymentService.resolveFromCallbackOrRecon(...)`. The command does not directly
capture/release funds or publish notification events.

### 6. Repository Mapping

| Role | Repository class/artifact | Path |
| :--- | :--- | :--- |
| Command interface | `PaymentCommand` | `src/main/java/com/paylink/payment/command/PaymentCommand.java` |
| Concrete retry command | `RetryUnknownPaymentCommand` | `src/main/java/com/paylink/payment/command/RetryUnknownPaymentCommand.java` |
| Scheduled invoker | `UnknownPaymentRetryScheduler` | `src/main/java/com/paylink/payment/scheduler/UnknownPaymentRetryScheduler.java` |
| Outcome, wallet, event, and retry hooks | `PaymentService` | `src/main/java/com/paylink/payment/service/PaymentService.java` |
| Due-payment query | `PaymentRepository.findDueUnknownPayments(...)` | `src/main/java/com/paylink/payment/repository/PaymentRepository.java` |
| Configured retry offsets | `ConfigurationService.UNKNOWN_RETRY_MINUTES` | `src/main/java/com/paylink/common/service/ConfigurationService.java` |
| State/command tests | `PaymentStateMachineTest`, `RetryCommandTest` | `src/test/java/com/paylink/payment/` |

---

## Final Verification

- `PaymentStateMachineTest` verifies every allowed Section 2.5 transition,
  illegal transitions, terminal-state departures, and audit rejection behavior.
- `RetryCommandTest` verifies confirmation completes and captures once, refusal
  transitions `UNKNOWN -> FAILED -> REFUNDED` and releases once, three
  inconclusive retries use absolute offsets and never auto-refund, future retries
  are not selected early, and subsequent ticks do not repeat financial effects.
