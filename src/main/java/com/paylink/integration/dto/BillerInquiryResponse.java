package com.paylink.integration.dto;

import java.math.BigDecimal;

public record BillerInquiryResponse(
        String billerCode,
        String accountIdentifier,
        String customerName,
        BigDecimal amountDue,
        String currency,
        String billingPeriod,
        String status,
        String sanitizedRawResponse
) {
}
