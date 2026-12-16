package com.paylink.common.event;

import com.paylink.common.model.PreferredLanguage;

import java.math.BigDecimal;

public record PaymentCompletedEvent(
        String paymentRef,
        Long customerId,
        String phone,
        String billerName,
        BigDecimal billAmount,
        BigDecimal serviceFee,
        BigDecimal totalAmount,
        String failureReason,
        PreferredLanguage preferredLanguage
) {
}
