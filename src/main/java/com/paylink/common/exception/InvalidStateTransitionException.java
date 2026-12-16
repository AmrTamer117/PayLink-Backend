package com.paylink.common.exception;

import org.springframework.http.HttpStatus;

public class InvalidStateTransitionException extends PayLinkException {

    public InvalidStateTransitionException(String message) {
        super(HttpStatus.CONFLICT.value(), "INVALID_STATE_TRANSITION", message);
    }
}
