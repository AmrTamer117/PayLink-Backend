package com.paylink.biller.exception;

import java.util.Map;

public class CatalogValidationException extends RuntimeException {
    private final Map<String, String> fieldErrors;

    public CatalogValidationException(String message, Map<String, String> fieldErrors) {
        super(message);
        this.fieldErrors = fieldErrors;
    }

    public Map<String, String> getFieldErrors() {
        return fieldErrors;
    }
}