package com.paylink.integration.dto;

import com.paylink.common.model.BillerResult;

public record BillerResponse(
        BillerResult result,
        String billerReference,
        String externalEventId,
        String errorCode,
        String message) {

    public static BillerResponse timeout(String code, String message) {
        return new BillerResponse(BillerResult.TIMEOUT, null, null, code, message);
    }
}
