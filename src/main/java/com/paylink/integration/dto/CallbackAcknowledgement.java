package com.paylink.integration.dto;

import com.paylink.integration.model.CallbackProcessingStatus;

public record CallbackAcknowledgement(
        String eventId,
        CallbackProcessingStatus processingStatus,
        boolean duplicate) {
}
