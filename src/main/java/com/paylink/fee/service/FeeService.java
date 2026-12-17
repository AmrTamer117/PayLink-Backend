package com.paylink.fee.service;

import com.paylink.fee.dto.CreatePromotionRequest;
import com.paylink.fee.dto.PromotionResponse;

import java.math.BigDecimal;
import java.util.List;

public interface FeeService {

    BigDecimal calculateFee(Long billerId, Long serviceId, BigDecimal billAmount);

    BigDecimal calculateCommission(BigDecimal serviceFee);

    PromotionResponse createPromotion(CreatePromotionRequest request, Long adminUserId);

    List<PromotionResponse> getAllPromotions();
}
