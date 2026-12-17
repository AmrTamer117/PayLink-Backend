package com.paylink.fee.service;

import com.paylink.biller.model.BillerStatus;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.service.AuditService;
import com.paylink.fee.dto.CreatePromotionRequest;
import com.paylink.fee.dto.PromotionResponse;
import com.paylink.fee.model.FeeRule;
import com.paylink.fee.model.FeeType;
import com.paylink.fee.model.Promotion;
import com.paylink.fee.repository.FeeRuleRepository;
import com.paylink.fee.repository.PromotionRepository;
import com.paylink.fee.strategy.FeeStrategy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class FeeServiceImpl implements FeeService {

    private static final BigDecimal ZERO_FEE = new BigDecimal("0.00");
    private static final BigDecimal COMMISSION_RATE = new BigDecimal("0.40");

    private final FeeRuleRepository feeRuleRepository;
    private final PromotionRepository promotionRepository;
    private final AuditService auditService;
    private final Map<FeeType, FeeStrategy> strategyMap;
    private final Clock clock;

    @Autowired
    public FeeServiceImpl(FeeRuleRepository feeRuleRepository,
                          PromotionRepository promotionRepository,
                          AuditService auditService,
                          List<FeeStrategy> strategies) {
        this(feeRuleRepository, promotionRepository, auditService, strategies, Clock.system(ZoneId.of("Africa/Cairo")));
    }

    public FeeServiceImpl(FeeRuleRepository feeRuleRepository,
                          PromotionRepository promotionRepository,
                          AuditService auditService,
                          List<FeeStrategy> strategies,
                          Clock clock) {
        this.feeRuleRepository = feeRuleRepository;
        this.promotionRepository = promotionRepository;
        this.auditService = auditService;
        this.strategyMap = strategies.stream()
                .collect(Collectors.toMap(
                        FeeStrategy::supportedType,
                        Function.identity(),
                        (a, b) -> a,
                        () -> new EnumMap<>(FeeType.class)
                ));
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public BigDecimal calculateFee(Long billerId, Long serviceId, BigDecimal billAmount) {
        validateInputs(billerId, serviceId, billAmount);

        LocalDate today = LocalDate.now(clock);
        boolean hasActivePromotion = promotionRepository.findByBillerIdAndActiveTrue(billerId)
                .stream()
                .anyMatch(promotion -> promotion.isValidOn(today));

        if (hasActivePromotion) {
            return ZERO_FEE;
        }

        FeeRule rule = feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE)
                .orElseThrow(() -> new IllegalArgumentException("No active fee rule found for serviceId: " + serviceId));

        FeeStrategy strategy = strategyMap.get(rule.getFeeType());
        if (strategy == null) {
            throw new IllegalStateException("No FeeStrategy registered for type: " + rule.getFeeType());
        }

        return strategy.calculate(rule, billAmount);
    }

    @Override
    public BigDecimal calculateCommission(BigDecimal serviceFee) {
        if (serviceFee == null || serviceFee.compareTo(BigDecimal.ZERO) <= 0) {
            return ZERO_FEE;
        }
        return serviceFee.multiply(COMMISSION_RATE).setScale(2, RoundingMode.HALF_UP);
    }

    @Override
    @Transactional
    public PromotionResponse createPromotion(CreatePromotionRequest request, Long adminUserId) {
        if (request.endDate().isBefore(request.startDate())) {
            throw new InvalidRequestException("endDate must not be before startDate");
        }

        Promotion promotion = Promotion.builder()
                .billerId(request.billerId())
                .description(request.description())
                .startDate(request.startDate())
                .endDate(request.endDate())
                .active(request.active() == null || request.active())
                .build();

        Promotion saved = promotionRepository.save(promotion);

        String auditReason = (request.reason() != null && !request.reason().isBlank())
                ? request.reason()
                : "Created promotion for biller " + saved.getBillerId();

        auditService.record(
                adminUserId,
                "CREATE_PROMOTION",
                "PROMOTION",
                saved.getId(),
                null,
                Map.of(
                        "billerId", saved.getBillerId(),
                        "description", saved.getDescription() != null ? saved.getDescription() : "",
                        "startDate", saved.getStartDate().toString(),
                        "endDate", saved.getEndDate().toString(),
                        "active", saved.isActive()
                ),
                auditReason
        );

        return PromotionResponse.from(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PromotionResponse> getAllPromotions() {
        return promotionRepository.findAll().stream()
                .map(PromotionResponse::from)
                .toList();
    }

    private void validateInputs(Long billerId, Long serviceId, BigDecimal billAmount) {
        if (billerId == null) {
            throw new IllegalArgumentException("billerId must not be null");
        }
        if (serviceId == null) {
            throw new IllegalArgumentException("serviceId must not be null");
        }
        if (billAmount == null || billAmount.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("billAmount must be non-null and non-negative");
        }
    }
}
