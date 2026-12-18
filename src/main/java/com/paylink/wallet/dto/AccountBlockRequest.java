package com.paylink.wallet.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AccountBlockRequest(
        @NotBlank(message = "Audit reason is required")
        @Size(max = 500, message = "Audit reason must not exceed 500 characters")
        String reason
) {
}
