package com.paylink.common.exception;

import org.springframework.http.HttpStatus;

public class LedgerImmutableException extends PayLinkException {

    public LedgerImmutableException(String message) {
        super(HttpStatus.METHOD_NOT_ALLOWED.value(), "LEDGER_IMMUTABLE", message);
    }
}
