package com.paylink.common.exception;

public class BusinessConflictException extends RuntimeException {

    private final String errorCode;

    public BusinessConflictException(String message) {
        this("BUSINESS_CONFLICT", message);
    }

    public BusinessConflictException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
