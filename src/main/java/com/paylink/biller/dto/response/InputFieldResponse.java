package com.paylink.biller.dto.response;

public record InputFieldResponse(
        Long id,
        String fieldName,
        String displayName,
        String dataType,
        boolean required,
        String validationRule,
        int displayOrder
) {}