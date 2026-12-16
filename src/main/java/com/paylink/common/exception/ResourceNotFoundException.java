package com.paylink.common.exception;

import org.springframework.http.HttpStatus;

public class ResourceNotFoundException extends PayLinkException {

    public ResourceNotFoundException(String message) {
        super(HttpStatus.NOT_FOUND.value(), "RESOURCE_NOT_FOUND", message);
    }
}
