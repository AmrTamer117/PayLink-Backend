package com.paylink.integration.dto;

import com.paylink.common.model.BillerResult;
import com.paylink.payment.model.PaymentStatus;

public record BillerGatewayResult(
        Long paymentId,
        BillerResult result,
        PaymentStatus paymentStatus,
        String billerReference,
        String errorCode,
        String message) {
}
