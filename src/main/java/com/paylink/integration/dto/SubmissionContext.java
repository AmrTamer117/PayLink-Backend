package com.paylink.integration.dto;

import com.paylink.biller.model.ProcessingMode;
import com.paylink.payment.model.PaymentStatus;

import java.math.BigDecimal;
import java.util.Map;

public record SubmissionContext(
        Long paymentId,
        Long billerId,
        String billerCode,
        ProcessingMode processingMode,
        int timeoutSeconds,
        String paymentReference,
        BigDecimal amount,
        Map<String, Object> customerInputs,
        PaymentStatus state) {
}
