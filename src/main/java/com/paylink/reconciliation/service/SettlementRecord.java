package com.paylink.reconciliation.service;

import java.math.BigDecimal;
import java.util.Map;

public record SettlementRecord(
        String paymentReference,
        String billerReference,
        String status,
        BigDecimal amount,
        Map<String, Object> rawRecord) {
}
