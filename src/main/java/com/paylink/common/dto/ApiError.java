package com.paylink.common.dto;

import java.time.Instant;
import java.util.Collections;
import java.util.Map;

public record ApiError(
        Instant timestamp,
        int status,
        String errorCode,
        String message,
        Map<String, Object> details
) {
    public ApiError {
        details = details == null ? Collections.emptyMap() : Map.copyOf(details);
    }

    public static ApiError of(int status, String errorCode, String message) {
        return new ApiError(Instant.now(), status, errorCode, message, Collections.emptyMap());
    }

    public static ApiError of(int status, String errorCode, String message, Map<String, Object> details) {
        return new ApiError(Instant.now(), status, errorCode, message, details);
    }
}
