package com.paylink;

import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.model.AuditLog;
import com.paylink.common.service.AuditService;
import com.paylink.fee.dto.CreatePromotionRequest;
import com.paylink.fee.dto.PromotionResponse;
import com.paylink.fee.model.Promotion;
import com.paylink.fee.repository.FeeRuleRepository;
import com.paylink.fee.repository.PromotionRepository;
import com.paylink.fee.service.FeeServiceImpl;
import com.paylink.fee.strategy.FixedFeeStrategy;
import com.paylink.fee.strategy.PercentageFeeStrategy;
import com.paylink.fee.strategy.TieredFeeStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminPromotionControllerTest {

    @Mock
    private FeeRuleRepository feeRuleRepository;

    @Mock
    private PromotionRepository promotionRepository;

    @Mock
    private AuditService auditService;

    private FeeServiceImpl feeService;

    @BeforeEach
    void setUp() {
        ZoneId cairo = ZoneId.of("Africa/Cairo");
        Clock clock = Clock.fixed(LocalDate.of(2026, 12, 16).atStartOfDay(cairo).toInstant(), cairo);
        feeService = new FeeServiceImpl(
                feeRuleRepository,
                promotionRepository,
                auditService,
                List.of(new FixedFeeStrategy(), new PercentageFeeStrategy(), new TieredFeeStrategy()),
                clock
        );
    }

    @Test
    void createPromotionPersistsAndWritesMandatoryAuditRecord() {
        CreatePromotionRequest request = new CreatePromotionRequest(
                1L,
                "December Electricity Promo",
                LocalDate.of(2026, 12, 15),
                LocalDate.of(2026, 12, 25),
                true,
                "Year-end campaign"
        );

        when(promotionRepository.save(any(Promotion.class))).thenAnswer(invocation -> {
            Promotion p = invocation.getArgument(0);
            p.setId(55L);
            p.setCreatedAt(Instant.now());
            return p;
        });
        when(auditService.record(eq(99L), eq("CREATE_PROMOTION"), eq("PROMOTION"), eq(55L), isNull(), anyMap(), eq("Year-end campaign")))
                .thenReturn(AuditLog.builder().build());

        PromotionResponse response = feeService.createPromotion(request, 99L);

        assertThat(response.id()).isEqualTo(55L);
        assertThat(response.billerId()).isEqualTo(1L);
        assertThat(response.active()).isTrue();
        verify(auditService).record(eq(99L), eq("CREATE_PROMOTION"), eq("PROMOTION"), eq(55L), isNull(), anyMap(), eq("Year-end campaign"));
    }

    @Test
    void createPromotionRejectsEndDateBeforeStartDate() {
        CreatePromotionRequest invalid = new CreatePromotionRequest(
                1L,
                "Invalid Dates",
                LocalDate.of(2026, 12, 20),
                LocalDate.of(2026, 12, 10),
                true,
                "Test"
        );

        assertThatThrownBy(() -> feeService.createPromotion(invalid, 99L))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("endDate");
    }

    @Test
    void getAllPromotionsReturnsMappedDtos() {
        when(promotionRepository.findAll()).thenReturn(List.of(
                Promotion.builder()
                        .id(1L)
                        .billerId(1L)
                        .description("Promo 1")
                        .startDate(LocalDate.of(2026, 12, 1))
                        .endDate(LocalDate.of(2026, 12, 31))
                        .active(true)
                        .createdAt(Instant.now())
                        .build()
        ));

        List<PromotionResponse> results = feeService.getAllPromotions();

        assertThat(results).hasSize(1);
        assertThat(results.get(0).description()).isEqualTo("Promo 1");
    }
}
