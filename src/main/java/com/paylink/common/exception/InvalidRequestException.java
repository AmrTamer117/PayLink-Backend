package com.paylink.common.exception;

import org.springframework.http.HttpStatus;

public class InvalidRequestException extends PayLinkException {

    public InvalidRequestException(String message) {
        super(HttpStatus.BAD_REQUEST.value(), "INVALID_REQUEST", message);
    }
}
