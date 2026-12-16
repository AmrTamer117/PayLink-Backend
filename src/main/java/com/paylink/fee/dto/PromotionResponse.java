package com.paylink.fee.dto;

import com.paylink.fee.model.Promotion;

import java.time.Instant;
import java.time.LocalDate;

public record PromotionResponse(
        Long id,
        Long billerId,
        String description,
        LocalDate startDate,
        LocalDate endDate,
        boolean active,
        Instant createdAt
) {
    public static PromotionResponse from(Promotion promotion) {
        return new PromotionResponse(
                promotion.getId(),
                promotion.getBillerId(),
                promotion.getDescription(),
                promotion.getStartDate(),
                promotion.getEndDate(),
                promotion.isActive(),
                promotion.getCreatedAt()
        );
    }
}
