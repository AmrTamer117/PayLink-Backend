package com.paylink.biller.dto.response;

import java.math.BigDecimal;
import java.util.List;

public record ServiceResponse(
        Long id,
        String name,
        BigDecimal minAmount,
        BigDecimal maxAmount,
        String status,
        List<InputFieldResponse> inputFields
) {}