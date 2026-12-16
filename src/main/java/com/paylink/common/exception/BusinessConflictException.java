package com.paylink.common.exception;

import org.springframework.http.HttpStatus;

public class BusinessConflictException extends PayLinkException {

    public BusinessConflictException(String message) {
        this("BUSINESS_CONFLICT", message);
    }

    public BusinessConflictException(String errorCode, String message) {
        super(HttpStatus.CONFLICT.value(), errorCode, message);
    }
}
