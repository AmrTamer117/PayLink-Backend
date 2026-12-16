package com.paylink.common.exception;

import java.util.Collections;
import java.util.Map;

public abstract class PayLinkException extends RuntimeException {

    private final int status;
    private final String errorCode;
    private final Map<String, Object> details;

    protected PayLinkException(int status, String errorCode, String message) {
        this(status, errorCode, message, Collections.emptyMap());
    }

    protected PayLinkException(int status, String errorCode, String message, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
        this.details = details == null ? Collections.emptyMap() : Map.copyOf(details);
    }

    public int getStatus() {
        return status;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}
