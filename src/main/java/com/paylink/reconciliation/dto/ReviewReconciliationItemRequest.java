package com.paylink.reconciliation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ReviewReconciliationItemRequest(
        @NotBlank(message = "reviewNote is required")
        @Size(max = 500, message = "reviewNote must not exceed 500 characters")
        String reviewNote
) {
}
