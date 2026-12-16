package com.paylink.common.exception;

public class InsufficientFundsException extends PayLinkException {

    private static final int UNPROCESSABLE_STATUS = 422;

    public InsufficientFundsException(String message) {
        super(UNPROCESSABLE_STATUS, "INSUFFICIENT_FUNDS", message);
    }
}
