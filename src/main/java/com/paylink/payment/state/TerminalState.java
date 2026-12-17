package com.paylink.payment.state;

import com.paylink.payment.model.PaymentStatus;

public final class TerminalState extends PaymentState {

    private final PaymentStatus status;

    public TerminalState(PaymentStatus status) {
        if (status == null || !status.isTerminal()) {
            throw new IllegalArgumentException("Status must be a terminal payment state");
        }
        this.status = status;
    }

    @Override
    public PaymentStatus status() {
        return status;
    }

    @Override
    public PaymentState transitionTo(PaymentStatus targetState) {
        return reject(targetState);
    }
}
