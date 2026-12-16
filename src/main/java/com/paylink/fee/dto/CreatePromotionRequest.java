package com.paylink.fee.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

public record CreatePromotionRequest(
        @NotNull(message = "billerId is required")
        Long billerId,

        @Size(max = 255, message = "description must not exceed 255 characters")
        String description,

        @NotNull(message = "startDate is required")
        LocalDate startDate,

        @NotNull(message = "endDate is required")
        LocalDate endDate,

        Boolean active,

        String reason
) {
}
