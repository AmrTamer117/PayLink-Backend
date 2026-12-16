package com.paylink.biller.dto.response;

public record BillerSummaryResponse(
        Long id,
        String code,
        String name,
        String category,
        String integrationType,
        int timeoutSeconds,
        String status
) {}