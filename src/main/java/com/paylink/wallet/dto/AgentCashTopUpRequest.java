package com.paylink.wallet.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record AgentCashTopUpRequest(
        @NotNull(message = "Top-up amount is required")
        BigDecimal amount,

        @Size(max = 255, message = "Reason must not exceed 255 characters")
        String reason
) {
}
