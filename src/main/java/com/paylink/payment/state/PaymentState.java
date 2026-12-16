package com.paylink.payment.state;

import com.paylink.common.exception.InvalidStateTransitionException;
import com.paylink.payment.model.PaymentStatus;

import java.util.Map;
import java.util.function.Supplier;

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

    protected final PaymentState next(PaymentStatus targetState) {
        return from(targetState);
    }

    protected final PaymentState reject(PaymentStatus targetState) {
        throw new InvalidStateTransitionException(
                "Cannot transition from " + status() + " to " + targetState);
    }
}
