package com.paylink.biller.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record InputFieldRequest(
        @NotBlank(message = "Field name is required")
        String fieldName,

        @NotBlank(message = "Display name is required")
        String displayName,

        @NotBlank(message = "Data type is required (STRING, INTEGER, DECIMAL, BOOLEAN)")
        String dataType,

        @NotNull(message = "Required flag must be specified")
        Boolean required,

        String validationRule,

        @NotNull(message = "Display order is required")
        @Min(value = 1, message = "Display order must be >= 1")
        Integer displayOrder
) {}