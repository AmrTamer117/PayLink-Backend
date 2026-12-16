package com.paylink;

import com.paylink.biller.model.BillerStatus;
import com.paylink.common.service.AuditService;
import com.paylink.fee.model.FeeRule;
import com.paylink.fee.model.FeeType;
import com.paylink.fee.model.Promotion;
import com.paylink.fee.repository.FeeRuleRepository;
import com.paylink.fee.repository.PromotionRepository;
import com.paylink.fee.service.FeeService;
import com.paylink.fee.service.FeeServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import com.paylink.fee.strategy.FixedFeeStrategy;
import com.paylink.fee.strategy.PercentageFeeStrategy;
import com.paylink.fee.strategy.TieredFeeStrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
    }

    @Nested
    @DisplayName("Agent Commission (40% of Service Fee)")
    class CommissionTests {

        @Test
        @DisplayName("calculates 40% exact commission on 2.50 EGP fee = 1.00 EGP")
        void shouldCalculate40PercentCommission() {
            assertThat(feeService.calculateCommission(new BigDecimal("2.50"))).isEqualByComparingTo("1.00");
            assertThat(feeService.calculateCommission(BigDecimal.ZERO)).isEqualByComparingTo("0.00");
        }
    }
}
