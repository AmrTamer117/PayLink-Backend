package com.paylink.payment.dto;

import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.Map;

public record CreateInquiryRequest(
        @NotNull(message = "billerId is required")
        Long billerId,

        @NotNull(message = "serviceId is required")
        Long serviceId,

        @NotNull(message = "inputValues are required")
        Map<String, Object> inputValues,

        BigDecimal amount
) {
}
