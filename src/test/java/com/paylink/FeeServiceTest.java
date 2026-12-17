package com.paylink;

import com.paylink.biller.model.BillerStatus;
import com.paylink.common.service.AuditService;
import com.paylink.fee.dto.CreatePromotionRequest;
import com.paylink.fee.dto.PromotionResponse;
import com.paylink.fee.model.FeeRule;
import com.paylink.fee.model.FeeType;
import com.paylink.fee.model.Promotion;
import com.paylink.fee.repository.FeeRuleRepository;
import com.paylink.fee.repository.PromotionRepository;
import com.paylink.fee.service.FeeService;
import com.paylink.fee.service.FeeServiceImpl;
import com.paylink.fee.strategy.FixedFeeStrategy;
import com.paylink.fee.strategy.PercentageFeeStrategy;
import com.paylink.fee.strategy.TieredFeeStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FeeServiceTest {

    private static final ZoneId CAIRO_ZONE = ZoneId.of("Africa/Cairo");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 16);

    @Mock
    private FeeRuleRepository feeRuleRepository;

    @Mock
    private PromotionRepository promotionRepository;

    @Mock
    private AuditService auditService;

    private FeeService feeService;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(TODAY.atStartOfDay(CAIRO_ZONE).toInstant(), CAIRO_ZONE);
        feeService = new FeeServiceImpl(
                feeRuleRepository,
                promotionRepository,
                auditService,
                List.of(new FixedFeeStrategy(), new PercentageFeeStrategy(), new TieredFeeStrategy()),
                fixedClock
        );
    }

    @Nested
    @DisplayName("Fixed Fee Strategy (Electricity & Water)")
    class FixedFeeTests {

        @Test
        @DisplayName("returns flat 2.50 EGP regardless of bill amount")
        void shouldCalculateFixedFee() {
            Long billerId = 1L;
            Long serviceId = 10L;

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(FeeRule.builder()
                            .id(1L)
                            .serviceId(serviceId)
                            .feeType(FeeType.FIXED)
                            .fixedAmount(new BigDecimal("2.50"))
                            .status(BillerStatus.ACTIVE)
                            .build()));

            BigDecimal fee = feeService.calculateFee(billerId, serviceId, new BigDecimal("350.00"));

            assertThat(fee).isEqualByComparingTo("2.50");
            assertThat(fee.scale()).isEqualTo(2);
        }

        @Test
        @DisplayName("returns flat 2.50 EGP for minimum and maximum bill amounts")
        void shouldCalculateFixedFeeAcrossBillRange() {
            Long billerId = 1L;
            Long serviceId = 10L;

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(FeeRule.builder()
                            .id(1L)
                            .serviceId(serviceId)
                            .feeType(FeeType.FIXED)
                            .fixedAmount(new BigDecimal("2.50"))
                            .status(BillerStatus.ACTIVE)
                            .build()));

            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("5.00")))
                    .isEqualByComparingTo("2.50");
            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("10000.00")))
                    .isEqualByComparingTo("2.50");
        }

        @Test
        @DisplayName("throws IllegalStateException when FIXED rule lacks fixedAmount")
        void shouldRejectNullFixedAmount() {
            FixedFeeStrategy strategy = new FixedFeeStrategy();
            FeeRule broken = FeeRule.builder().feeType(FeeType.FIXED).fixedAmount(null).build();

            assertThatThrownBy(() -> strategy.calculate(broken, new BigDecimal("100.00")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("fixedAmount");
        }
    }

    @Nested
    @DisplayName("Percentage Fee Strategy (Mobile Top-Up: 1.5%, min 1.00 EGP)")
    class PercentageFeeTests {

        private FeeRule topUpRule(Long serviceId) {
            return FeeRule.builder()
                    .id(2L)
                    .serviceId(serviceId)
                    .feeType(FeeType.PERCENTAGE)
                    .percentageRate(new BigDecimal("0.0150"))
                    .minFee(new BigDecimal("1.00"))
                    .status(BillerStatus.ACTIVE)
                    .build();
        }

        @Test
        @DisplayName("applies 1.00 EGP minimum when 1.5% of 50.00 EGP is 0.75 EGP")
        void shouldApplyMinimumFeeFor50Egp() {
            Long billerId = 3L;
            Long serviceId = 30L;

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(topUpRule(serviceId)));

            BigDecimal fee = feeService.calculateFee(billerId, serviceId, new BigDecimal("50.00"));

            assertThat(fee).isEqualByComparingTo("1.00");
        }

        @Test
        @DisplayName("applies 1.00 EGP minimum on fractional piaster amount 33.33 EGP (NFR-02)")
        void shouldApplyMinimumFeeForFractionalAmount() {
            Long billerId = 3L;
            Long serviceId = 30L;

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(topUpRule(serviceId)));

            BigDecimal fee = feeService.calculateFee(billerId, serviceId, new BigDecimal("33.33"));

            assertThat(fee).isEqualByComparingTo("1.00");
        }

        @Test
        @DisplayName("calculates exact 1.50 EGP when 1.5% of 100.00 EGP exceeds minimum")
        void shouldCalculatePercentageAboveMinimum() {
            Long billerId = 3L;
            Long serviceId = 30L;

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(topUpRule(serviceId)));

            BigDecimal fee = feeService.calculateFee(billerId, serviceId, new BigDecimal("100.00"));

            assertThat(fee).isEqualByComparingTo("1.50");
        }

        @Test
        @DisplayName("enforces exact floor boundary (66.66 -> 1.00, 66.67 -> 1.00, 67.00 -> 1.01) and HALF_UP rounding")
        void shouldEnforceExactFloorAndRoundingBoundaries() {
            Long billerId = 3L;
            Long serviceId = 30L;

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(topUpRule(serviceId)));

            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("66.66")))
                    .isEqualByComparingTo("1.00");
            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("66.67")))
                    .isEqualByComparingTo("1.00");
            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("67.00")))
                    .isEqualByComparingTo("1.01");
            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("133.33")))
                    .isEqualByComparingTo("2.00");
            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("133.67")))
                    .isEqualByComparingTo("2.01");
            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("200.00")))
                    .isEqualByComparingTo("3.00");
        }

        @Test
        @DisplayName("calculates raw percentage without floor when minFee is null, and rejects null percentageRate")
        void shouldHandleNullMinFeeAndRejectNullRate() {
            PercentageFeeStrategy strategy = new PercentageFeeStrategy();
            FeeRule noFloorRule = FeeRule.builder()
                    .feeType(FeeType.PERCENTAGE)
                    .percentageRate(new BigDecimal("0.0150"))
                    .minFee(null)
                    .build();

            assertThat(strategy.calculate(noFloorRule, new BigDecimal("50.00")))
                    .isEqualByComparingTo("0.75");

            FeeRule missingRateRule = FeeRule.builder()
                    .feeType(FeeType.PERCENTAGE)
                    .percentageRate(null)
                    .build();
            assertThatThrownBy(() -> strategy.calculate(missingRateRule, new BigDecimal("50.00")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("percentageRate");
        }
    }

    @Nested
    @DisplayName("Tiered Fee Strategy (Internet: 2.00 EGP <= 200.00, 4.00 EGP > 200.00)")
    class TieredFeeTests {

        private FeeRule internetRule(Long serviceId) {
            return FeeRule.builder()
                    .id(3L)
                    .serviceId(serviceId)
                    .feeType(FeeType.TIERED)
                    .fixedAmount(new BigDecimal("2.00"))
                    .tierThreshold(new BigDecimal("200.00"))
                    .feeAboveThreshold(new BigDecimal("4.00"))
                    .status(BillerStatus.ACTIVE)
                    .build();
        }

        @Test
        @DisplayName("charges 2.00 EGP at exact 200.00 EGP boundary")
        void shouldChargeLowerTierAtExactBoundary() {
            Long billerId = 4L;
            Long serviceId = 40L;

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(internetRule(serviceId)));

            BigDecimal fee = feeService.calculateFee(billerId, serviceId, new BigDecimal("200.00"));

            assertThat(fee).isEqualByComparingTo("2.00");
        }

        @Test
        @DisplayName("charges 4.00 EGP at 200.01 EGP boundary")
        void shouldChargeUpperTierOnePiasterAboveBoundary() {
            Long billerId = 4L;
            Long serviceId = 40L;

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(internetRule(serviceId)));

            BigDecimal fee = feeService.calculateFee(billerId, serviceId, new BigDecimal("200.01"));

            assertThat(fee).isEqualByComparingTo("4.00");
        }

        @Test
        @DisplayName("charges lower tier for low amounts, upper tier for high amounts, and rejects incomplete tier rule")
        void shouldHandleTierExtremesAndMissingFields() {
            Long billerId = 4L;
            Long serviceId = 40L;

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(internetRule(serviceId)));

            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("5.00")))
                    .isEqualByComparingTo("2.00");
            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("10000.00")))
                    .isEqualByComparingTo("4.00");

            TieredFeeStrategy strategy = new TieredFeeStrategy();
            FeeRule missingThreshold = FeeRule.builder()
                    .feeType(FeeType.TIERED)
                    .fixedAmount(new BigDecimal("2.00"))
                    .feeAboveThreshold(new BigDecimal("4.00"))
                    .build();
            assertThatThrownBy(() -> strategy.calculate(missingThreshold, new BigDecimal("100.00")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("tierThreshold");
        }
    }

    @Nested
    @DisplayName("Promotion Waiver & Fallback Rules (FR-16)")
    class PromotionTests {

        @Test
        @DisplayName("waives fee to 0.00 EGP for promoted biller on inclusive [startDate, endDate] bounds")
        void shouldWaiveFeeDuringActivePromotion() {
            Long promotedBillerId = 1L;
            Long serviceId = 10L;

            Promotion activePromo = Promotion.builder()
                    .id(100L)
                    .billerId(promotedBillerId)
                    .description("Zero Fee Promo")
                    .startDate(TODAY)
                    .endDate(TODAY)
                    .active(true)
                    .build();

            when(promotionRepository.findByBillerIdAndActiveTrue(promotedBillerId)).thenReturn(List.of(activePromo));

            BigDecimal fee = feeService.calculateFee(promotedBillerId, serviceId, new BigDecimal("350.00"));

            assertThat(fee).isEqualByComparingTo("0.00");
            verifyNoInteractions(feeRuleRepository);
        }

        @Test
        @DisplayName("does not apply promotion to a different biller")
        void shouldNotWaiveFeeForUnpromotedBiller() {
            Long otherBillerId = 2L;
            Long serviceId = 20L;

            when(promotionRepository.findByBillerIdAndActiveTrue(otherBillerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(FeeRule.builder()
                            .serviceId(serviceId)
                            .feeType(FeeType.FIXED)
                            .fixedAmount(new BigDecimal("2.50"))
                            .status(BillerStatus.ACTIVE)
                            .build()));

            BigDecimal fee = feeService.calculateFee(otherBillerId, serviceId, new BigDecimal("200.00"));

            assertThat(fee).isEqualByComparingTo("2.50");
        }

        @Test
        @DisplayName("falls back to normal fee rule when promotion is expired")
        void shouldFallbackWhenPromotionExpired() {
            Long billerId = 1L;
            Long serviceId = 10L;

            Promotion expiredPromo = Promotion.builder()
                    .id(101L)
                    .billerId(billerId)
                    .startDate(TODAY.minusDays(10))
                    .endDate(TODAY.minusDays(1))
                    .active(true)
                    .build();

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of(expiredPromo));
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(FeeRule.builder()
                            .serviceId(serviceId)
                            .feeType(FeeType.FIXED)
                            .fixedAmount(new BigDecimal("2.50"))
                            .status(BillerStatus.ACTIVE)
                            .build()));

            BigDecimal fee = feeService.calculateFee(billerId, serviceId, new BigDecimal("350.00"));

            assertThat(fee).isEqualByComparingTo("2.50");
        }

        @Test
        @DisplayName("falls back to normal fee rule when promotion is inactive even within dates")
        void shouldFallbackWhenPromotionInactive() {
            Long billerId = 1L;
            Long serviceId = 10L;

            Promotion inactivePromo = Promotion.builder()
                    .id(102L)
                    .billerId(billerId)
                    .startDate(TODAY.minusDays(1))
                    .endDate(TODAY.plusDays(5))
                    .active(false)
                    .build();

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of(inactivePromo));
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(FeeRule.builder()
                            .serviceId(serviceId)
                            .feeType(FeeType.FIXED)
                            .fixedAmount(new BigDecimal("2.50"))
                            .status(BillerStatus.ACTIVE)
                            .build()));

            BigDecimal fee = feeService.calculateFee(billerId, serviceId, new BigDecimal("350.00"));

            assertThat(fee).isEqualByComparingTo("2.50");
        }

        @Test
        @DisplayName("throws IllegalArgumentException when no active fee rule exists")
        void shouldThrowWhenFeeRuleMissing() {
            Long billerId = 99L;
            Long serviceId = 999L;

            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.empty());

            assertThatThrownBy(() -> feeService.calculateFee(billerId, serviceId, new BigDecimal("100.00")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("999");
        }

        @Test
        @DisplayName("waives fee on exact inclusive startDate boundary and exact inclusive endDate boundary")
        void shouldWaiveFeeOnExactStartDateAndEndDateBoundaries() {
            Long billerId = 1L;
            Long serviceId = 10L;

            Promotion startsToday = Promotion.builder()
                    .id(201L)
                    .billerId(billerId)
                    .startDate(TODAY)
                    .endDate(TODAY.plusDays(7))
                    .active(true)
                    .build();
            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of(startsToday));
            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("300.00")))
                    .isEqualByComparingTo("0.00");

            Promotion endsToday = Promotion.builder()
                    .id(202L)
                    .billerId(billerId)
                    .startDate(TODAY.minusDays(7))
                    .endDate(TODAY)
                    .active(true)
                    .build();
            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of(endsToday));
            assertThat(feeService.calculateFee(billerId, serviceId, new BigDecimal("300.00")))
                    .isEqualByComparingTo("0.00");

            verifyNoInteractions(feeRuleRepository);
        }

        @Test
        @DisplayName("does not waive fee one day before promotion startDate")
        void shouldNotWaiveFeeBeforeStartDate() {
            Long billerId = 1L;
            Long serviceId = 10L;

            Promotion startsTomorrow = Promotion.builder()
                    .id(203L)
                    .billerId(billerId)
                    .startDate(TODAY.plusDays(1))
                    .endDate(TODAY.plusDays(10))
                    .active(true)
                    .build();
            when(promotionRepository.findByBillerIdAndActiveTrue(billerId)).thenReturn(List.of(startsTomorrow));
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(FeeRule.builder()
                            .serviceId(serviceId)
                            .feeType(FeeType.FIXED)
                            .fixedAmount(new BigDecimal("2.50"))
                            .status(BillerStatus.ACTIVE)
                            .build()));

            BigDecimal fee = feeService.calculateFee(billerId, serviceId, new BigDecimal("300.00"));

            assertThat(fee).isEqualByComparingTo("2.50");
        }

        @Test
        @DisplayName("throws IllegalStateException when FeeRule FeeType has no registered strategy")
        void shouldThrowWhenStrategyNotRegistered() {
            Clock fixedClock = Clock.fixed(TODAY.atStartOfDay(CAIRO_ZONE).toInstant(), CAIRO_ZONE);
            FeeService limitedService = new FeeServiceImpl(
                    feeRuleRepository, promotionRepository, auditService,
                    List.of(new FixedFeeStrategy()), fixedClock
            );

            when(promotionRepository.findByBillerIdAndActiveTrue(4L)).thenReturn(List.of());
            when(feeRuleRepository.findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(40L, BillerStatus.ACTIVE))
                    .thenReturn(Optional.of(FeeRule.builder()
                            .serviceId(40L)
                            .feeType(FeeType.TIERED)
                            .status(BillerStatus.ACTIVE)
                            .build()));

            assertThatThrownBy(() -> limitedService.calculateFee(4L, 40L, new BigDecimal("150.00")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("TIERED");
        }

        @Test
        @DisplayName("validates null billerId, null serviceId, and null/negative billAmount")
        void shouldValidateCalculateFeeArguments() {
            assertThatThrownBy(() -> feeService.calculateFee(null, 10L, new BigDecimal("100.00")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("billerId");
            assertThatThrownBy(() -> feeService.calculateFee(1L, null, new BigDecimal("100.00")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("serviceId");
            assertThatThrownBy(() -> feeService.calculateFee(1L, 10L, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("billAmount");
            assertThatThrownBy(() -> feeService.calculateFee(1L, 10L, new BigDecimal("-0.01")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("billAmount");
        }
    }

    @Nested
    @DisplayName("Agent Commission (40% of Service Fee)")
    class CommissionTests {

        @Test
        @DisplayName("calculates 40% exact commission on 2.50 EGP fee = 1.00 EGP")
        void shouldCalculate40PercentCommission() {
            assertThat(feeService.calculateCommission(new BigDecimal("2.50"))).isEqualByComparingTo("1.00");
            assertThat(feeService.calculateCommission(new BigDecimal("1.33"))).isEqualByComparingTo("0.53");
            assertThat(feeService.calculateCommission(BigDecimal.ZERO)).isEqualByComparingTo("0.00");
            assertThat(feeService.calculateCommission(null)).isEqualByComparingTo("0.00");
            assertThat(feeService.calculateCommission(new BigDecimal("-5.00"))).isEqualByComparingTo("0.00");
        }

        @Test
        @DisplayName("createPromotion defaults active=true and default audit reason when omitted")
        void shouldDefaultActiveAndAuditReasonWhenOmitted() {
            CreatePromotionRequest req = new CreatePromotionRequest(
                    3L, null, TODAY, TODAY.plusDays(5), null, "   "
            );
            when(promotionRepository.save(any(Promotion.class))).thenAnswer(inv -> {
                Promotion p = inv.getArgument(0);
                p.setId(77L);
                p.setCreatedAt(Instant.now());
                return p;
            });

            PromotionResponse response = feeService.createPromotion(req, 5L);

            assertThat(response.active()).isTrue();
            verify(auditService).record(
                    eq(5L), eq("CREATE_PROMOTION"), eq("PROMOTION"), eq(77L),
                    isNull(), anyMap(), eq("Created promotion for biller 3")
            );
        }
    }
}
