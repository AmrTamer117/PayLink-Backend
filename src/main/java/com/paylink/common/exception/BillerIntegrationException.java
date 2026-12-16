package com.paylink.common.exception;

import org.springframework.http.HttpStatus;

public class BillerIntegrationException extends RuntimeException {

    private final HttpStatus httpStatus;
    private final String errorCode;

    public BillerIntegrationException(String message) {
        this(HttpStatus.BAD_GATEWAY, "BILLER_INTEGRATION_ERROR", message);
    }

    public BillerIntegrationException(HttpStatus httpStatus, String errorCode, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
    }

    public static BillerIntegrationException timeout(String message) {
        return new BillerIntegrationException(HttpStatus.GATEWAY_TIMEOUT, "BILLER_TIMEOUT", message);
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
