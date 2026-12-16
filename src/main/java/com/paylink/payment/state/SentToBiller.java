package com.paylink.payment.state;

import com.paylink.payment.model.PaymentStatus;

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
