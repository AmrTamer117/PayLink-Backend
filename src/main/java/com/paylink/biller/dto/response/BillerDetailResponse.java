package com.paylink.biller.dto.response;

import java.util.List;

public record BillerDetailResponse(
        Long id,
        String code,
        String name,
        String category,
        String integrationType,
        int timeoutSeconds,
        String status,
        List<ServiceResponse> services
) {}