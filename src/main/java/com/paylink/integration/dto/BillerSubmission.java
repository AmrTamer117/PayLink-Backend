package com.paylink.integration.dto;

import java.math.BigDecimal;
import java.util.Map;

public record BillerSubmission(
        Long paymentId,
        String paymentReference,
        BigDecimal amount,
        Map<String, Object> customerInputs) {
}
