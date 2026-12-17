package com.paylink.payment.dto;

import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

public record PaymentResponse(
        Long paymentId,
        String reference,
        Long inquiryId,
        Long customerId,
        Long billerId,
        Long serviceId,
        Map<String, Object> inputValues,
        BigDecimal billAmount,
        BigDecimal serviceFee,
        BigDecimal totalAmount,
        String currency,
        PaymentStatus state,
        String failureReason,
        String billerReference,
        Instant nextRetryAt,
        Instant createdAt,
        Instant completedAt
) {
    public static PaymentResponse from(Payment payment) {
        return new PaymentResponse(
                payment.getId(),
                payment.getReference(),
                payment.getInquiryId(),
                payment.getCustomerId(),
                payment.getBillerId(),
                payment.getServiceId(),
                payment.getInputValues(),
                payment.getBillAmount(),
                payment.getServiceFee(),
                payment.getTotalAmount(),
                "EGP",
                payment.getState(),
                payment.getFailureReason(),
                payment.getBillerReference(),
                payment.getNextRetryAt(),
                payment.getCreatedAt(),
                payment.getCompletedAt()
        );
    }
}
