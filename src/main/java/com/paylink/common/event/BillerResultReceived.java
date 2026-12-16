package com.paylink.common.event;

import com.paylink.common.model.BillerResult;

import java.math.BigDecimal;
import java.time.Instant;

public record BillerResultReceived(
        String billerCode,
        String paymentReference,
        String billerReference,
        String externalEventId,
        BillerResult result,
        BigDecimal amount,
        String currency,
        String failureReason,
        String sanitizedRawResponse,
        Instant occurredAt
) {
}
