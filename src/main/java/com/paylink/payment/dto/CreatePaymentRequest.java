package com.paylink.payment.dto;

import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

public record CreatePaymentRequest(
        @NotNull(message = "inquiryId is required")
        Long inquiryId,

        BigDecimal amount
) {
}
