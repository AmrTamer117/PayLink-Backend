package com.paylink.integration.dto;

import com.paylink.common.model.BillerResult;

import java.time.Instant;

public record BillerPaymentResponse(
        String billerCode,
        String paymentReference,
        String billerReference,
        BillerResult result,
        String failureReason,
        String errorCode,
        String sanitizedRawResponse,
        Instant timestamp
) {
}
