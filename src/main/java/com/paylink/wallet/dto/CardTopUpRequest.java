package com.paylink.wallet.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.math.BigDecimal;

public record CardTopUpRequest(
        @NotNull(message = "Top-up amount is required")
        BigDecimal amount,

        @NotBlank(message = "Card number is required")
        @Pattern(regexp = "^[0-9]{12,19}$", message = "Card number must contain 12 to 19 digits")
        String cardNumber,

        Boolean simulateFailure
) {
}
