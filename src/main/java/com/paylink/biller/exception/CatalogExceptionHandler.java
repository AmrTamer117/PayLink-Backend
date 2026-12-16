package com.paylink.biller.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice(basePackages = "com.paylink.biller")
public class CatalogExceptionHandler {

    @ExceptionHandler(CatalogNotFoundException.class)
    public ResponseEntity handleNotFound(CatalogNotFoundException ex) {
        return buildError(HttpStatus.NOT_FOUND, "CATALOG_NOT_FOUND", ex.getMessage(), Map.of());
    }

    @ExceptionHandler(CatalogConflictException.class)
    public ResponseEntity handleConflict(CatalogConflictException ex) {
        return buildError(HttpStatus.CONFLICT, "CATALOG_CONFLICT", ex.getMessage(), Map.of());
    }

    @ExceptionHandler(CatalogValidationException.class)
    public ResponseEntity handleValidation(CatalogValidationException ex) {
        return buildError(HttpStatus.BAD_REQUEST, "CATALOG_VALIDATION_ERROR", ex.getMessage(), ex.getFieldErrors());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity handleBeanValidation(MethodArgumentNotValidException ex) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(err -> errors.put(err.getField(), err.getDefaultMessage()));
        return buildError(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Request validation failed", errors);
    }

    private ResponseEntity buildError(
            HttpStatus status, String code, String message, Map<String, String> fieldErrors) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", status.value());
        body.put("error", code);
        body.put("message", message);
        if (!fieldErrors.isEmpty()) {
            body.put("fieldErrors", fieldErrors);
        }
        return ResponseEntity.status(status).body(body);
    }
}