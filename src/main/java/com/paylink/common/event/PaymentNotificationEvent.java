package com.paylink.common.event;

import com.paylink.common.model.PreferredLanguage;

import java.math.BigDecimal;

/** A stable Kafka contract shared by payment processing and notification delivery. */
public record PaymentNotificationEvent(
        String eventType,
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
    public static final String PAYMENT_COMPLETED = "PAYMENT_COMPLETED";
    public static final String PAYMENT_FAILED = "PAYMENT_FAILED";
    public static final String PAYMENT_UNKNOWN = "PAYMENT_UNKNOWN";

    public static PaymentNotificationEvent from(PaymentCompletedEvent event) {
        return new PaymentNotificationEvent(PAYMENT_COMPLETED, event.paymentRef(), event.customerId(),
                event.phone(), event.billerName(), event.billAmount(), event.serviceFee(), event.totalAmount(),
                event.failureReason(), event.preferredLanguage());
    }

    public static PaymentNotificationEvent from(PaymentFailedEvent event) {
        return new PaymentNotificationEvent(PAYMENT_FAILED, event.paymentRef(), event.customerId(),
                event.phone(), event.billerName(), event.billAmount(), event.serviceFee(), event.totalAmount(),
                event.failureReason(), event.preferredLanguage());
    }

    public static PaymentNotificationEvent from(PaymentUnknownEvent event) {
        return new PaymentNotificationEvent(PAYMENT_UNKNOWN, event.paymentRef(), event.customerId(),
                event.phone(), event.billerName(), event.billAmount(), event.serviceFee(), event.totalAmount(),
                event.failureReason(), event.preferredLanguage());
    }
}
