package com.paylink.common.exception;

import org.springframework.http.HttpStatus;

public class BillerIntegrationException extends PayLinkException {

    public BillerIntegrationException(String message) {
        this(HttpStatus.BAD_GATEWAY, "BILLER_INTEGRATION_ERROR", message);
    }

    public BillerIntegrationException(HttpStatus httpStatus, String errorCode, String message) {
        super(httpStatus.value(), errorCode, message);
    }

    public static BillerIntegrationException timeout(String message) {
        return new BillerIntegrationException(HttpStatus.GATEWAY_TIMEOUT, "BILLER_TIMEOUT", message);
    }
}
