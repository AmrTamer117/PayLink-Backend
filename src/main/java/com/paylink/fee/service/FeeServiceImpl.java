package com.paylink.fee.service;

import com.paylink.common.service.AuditService;
import com.paylink.fee.dto.CreatePromotionRequest;
import com.paylink.fee.dto.PromotionResponse;
import com.paylink.fee.repository.FeeRuleRepository;
import com.paylink.fee.repository.PromotionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.ZoneId;
import java.util.List;

@Service
public class FeeServiceImpl implements FeeService {

    private final FeeRuleRepository feeRuleRepository;
    private final PromotionRepository promotionRepository;
    private final AuditService auditService;
    private final Clock clock;

    @Autowired
    public FeeServiceImpl(FeeRuleRepository feeRuleRepository,
                          PromotionRepository promotionRepository,
                          AuditService auditService) {
        this(feeRuleRepository, promotionRepository, auditService, Clock.system(ZoneId.of("Africa/Cairo")));
    }

    public FeeServiceImpl(FeeRuleRepository feeRuleRepository,
                          PromotionRepository promotionRepository,
                          AuditService auditService,
                          Clock clock) {
        this.feeRuleRepository = feeRuleRepository;
        this.promotionRepository = promotionRepository;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Override
    public BigDecimal calculateFee(Long billerId, Long serviceId, BigDecimal billAmount) {
        throw new UnsupportedOperationException("Not implemented yet (TDD Red phase)");
    }

    @Override
    public BigDecimal calculateCommission(BigDecimal serviceFee) {
        throw new UnsupportedOperationException("Not implemented yet (TDD Red phase)");
    }

    @Override
    public PromotionResponse createPromotion(CreatePromotionRequest request, Long adminUserId) {
        throw new UnsupportedOperationException("Not implemented yet (TDD Red phase)");
    }

    @Override
    public List<PromotionResponse> getAllPromotions() {
        throw new UnsupportedOperationException("Not implemented yet (TDD Red phase)");
    }
}