package com.paylink.payment.state;

import com.paylink.payment.model.PaymentStatus;

public final class FundsHeld extends PaymentState {

    @Override
    public PaymentStatus status() {
        return PaymentStatus.FUNDS_HELD;
    }

    @Override
    public PaymentState transitionTo(PaymentStatus targetState) {
        if (targetState == PaymentStatus.SENT_TO_BILLER) {
            return next(targetState);
        }
        return reject(targetState);
    }
}
