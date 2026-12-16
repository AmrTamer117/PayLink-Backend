package com.paylink.integration.service;

import com.paylink.common.model.BillerResult;

import java.util.Locale;

public final class BillerStatusNormalizer {

    private BillerStatusNormalizer() {
    }

    public static BillerResult normalize(String status) {
        if (status == null) {
            return null;
        }
        return switch (status.trim().toUpperCase(Locale.ROOT)) {
            case "ACCEPTED", "PENDING", "PROCESSING" -> BillerResult.ACCEPTED;
            case "SUCCESS", "COMPLETED", "PAID" -> BillerResult.SUCCESS;
            case "FAILED", "REFUSED", "REJECTED", "OVERPAYMENT_NOT_ALLOWED" ->
                    BillerResult.FAILED;
            default -> null;
        };
    }
}
