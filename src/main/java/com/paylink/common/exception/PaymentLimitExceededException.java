package com.paylink.common.exception;

public class PaymentLimitExceededException extends PayLinkException {

    private static final int UNPROCESSABLE_STATUS = 422;

    public PaymentLimitExceededException(String message) {
        super(UNPROCESSABLE_STATUS, "PAYMENT_LIMIT_EXCEEDED", message);
    }
}
