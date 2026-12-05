package com.paylink.payment.model;

public enum PaymentStatus {
    INITIATED,
    FUNDS_HELD,
    SENT_TO_BILLER,
    UNKNOWN,
    COMPLETED,
    FAILED,
    REFUNDED,
    REJECTED;

    public boolean isTerminal() {
        return this == COMPLETED || this == REJECTED || this == REFUNDED;
    }
}