package com.paylink.integration.dto;

public record CallbackPayload(
        String eventId,
        String paymentReference,
        String status,
        String billerReference,
        String message) {
}
