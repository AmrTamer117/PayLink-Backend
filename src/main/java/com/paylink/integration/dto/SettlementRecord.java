package com.paylink.integration.dto;

import com.paylink.common.model.BillerResult;

import java.math.BigDecimal;
import java.time.Instant;

public record SettlementRecord(
        String billerCode,
        String paymentReference,
        String billerReference,
        BigDecimal amount,
        String currency,
        BillerResult status,
        Instant settledAt
) {
}
