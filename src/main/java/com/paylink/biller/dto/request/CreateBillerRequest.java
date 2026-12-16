package com.paylink.biller.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record CreateBillerRequest(
        @NotBlank(message = "Biller code is required")
        @Size(max = 50, message = "Biller code must not exceed 50 characters")
        String code,

        @NotBlank(message = "Biller name is required")
        @Size(max = 100, message = "Biller name must not exceed 100 characters")
        String name,

        @NotBlank(message = "Category is required")
        @Size(max = 50, message = "Category must not exceed 50 characters")
        String category,

        @NotBlank(message = "Integration type is required (SYNC, ASYNC_CALLBACK, BATCH)")
        String integrationType,

        @NotNull(message = "Timeout in seconds is required")
        @Min(value = 1, message = "Timeout must be at least 1 second")
        @Max(value = 120, message = "Timeout must not exceed 120 seconds")
        Integer timeoutSeconds,

        @Valid
        List<CreateServiceRequest> services,

        String reason
) {}