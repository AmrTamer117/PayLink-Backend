package com.paylink.payment.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

public record BillInquiryResponse(
        Long inquiryId,
        Long billerId,
        String billerCode,
        String billerName,
        Long serviceId,
        String serviceName,
        Map<String, Object> inputValues,
        String customerName,
        BigDecimal billAmount,
        BigDecimal serviceFee,
        BigDecimal totalAmount,
        String currency,
        Instant createdAt,
        Instant expiresAt
) {
}
