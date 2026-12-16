package com.paylink.common.exception;

public class PaymentLimitExceededException extends RuntimeException {

    public PaymentLimitExceededException(String message) {
        super(message);
    }
}
