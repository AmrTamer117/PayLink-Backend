package com.paylink.integration.dto;

public record CallbackAckResponse(
        String status,
        String eventId,
        String reference,
        String message
) {
}
