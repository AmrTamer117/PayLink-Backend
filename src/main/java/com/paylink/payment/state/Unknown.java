package com.paylink.payment.state;

import com.paylink.payment.model.PaymentStatus;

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
