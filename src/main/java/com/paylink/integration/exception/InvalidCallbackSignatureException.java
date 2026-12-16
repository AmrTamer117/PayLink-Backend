package com.paylink.integration.exception;

import com.paylink.common.exception.PayLinkException;
import org.springframework.http.HttpStatus;

public class InvalidCallbackSignatureException extends PayLinkException {

    public InvalidCallbackSignatureException(String message) {
        super(HttpStatus.UNAUTHORIZED.value(), "INVALID_SIGNATURE", message);
    }
}
