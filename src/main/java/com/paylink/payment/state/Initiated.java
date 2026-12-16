package com.paylink.payment.state;

import com.paylink.payment.model.PaymentStatus;

public final class Initiated extends PaymentState {

    @Override
    public PaymentStatus status() {
        return PaymentStatus.INITIATED;
    }

    @Override
    public PaymentState transitionTo(PaymentStatus targetState) {
        if (targetState == PaymentStatus.FUNDS_HELD
                || targetState == PaymentStatus.REJECTED) {
            return next(targetState);
        }
        return reject(targetState);
    }
}
