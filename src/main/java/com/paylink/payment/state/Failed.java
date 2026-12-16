package com.paylink.payment.state;

import com.paylink.payment.model.PaymentStatus;

public final class Failed extends PaymentState {

    @Override
    public PaymentStatus status() {
        return PaymentStatus.FAILED;
    }

    @Override
    public PaymentState transitionTo(PaymentStatus targetState) {
        if (targetState == PaymentStatus.REFUNDED) {
            return next(targetState);
        }
        return reject(targetState);
    }
}
