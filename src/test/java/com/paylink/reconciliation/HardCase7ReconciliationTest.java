package com.paylink.reconciliation;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.authentication.security.CustomUserDetailsService;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.reconciliation.dto.ReviewReconciliationItemRequest;
import com.paylink.reconciliation.dto.RunReconciliationRequest;
import com.paylink.reconciliation.model.ReconciliationItem;
import com.paylink.reconciliation.model.ReconciliationReport;
import com.paylink.reconciliation.model.ReviewStatus;
import com.paylink.reconciliation.repository.ReconciliationItemRepository;
import com.paylink.reconciliation.repository.ReconciliationReportRepository;
import com.paylink.reconciliation.service.ReconciliationService;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.dto.WalletBalanceDto;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.service.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "paylink.notifications.kafka.enabled=true",
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "spring.kafka.consumer.auto-offset-reset=earliest",
        "spring.kafka.listener.auto-startup=true",
        "spring.kafka.admin.auto-create=true",
        "paylink.notification.retry-poll-ms=3600000",
        "paylink.payment.unknown-retry-poll-ms=3600000"
})
@AutoConfigureMockMvc
@EmbeddedKafka(partitions = 1, topics = {
        "paylink.payment-events", "paylink.payment-events.dlq", "paylink.reconciliation-events"
})
@DirtiesContext
class HardCase7ReconciliationTest {

    private static final ZoneId CAIRO_ZONE = ZoneId.of("Africa/Cairo");
    private static final String SUPPORT_PHONE = "01000000002";
    private static final String DEMO_CARD_NUMBER = "4111111111111111";
    private static final String DEMO_BCRYPT_HASH =
            "$2a$10$sHIeP.ArZBwvJvDmFIviBONf7Vz5y2GFvIg4hdBeJCCb3.rIy3HLC";
    private static final BigDecimal INITIAL_TOPUP = new BigDecimal("1000.00");
    private static final BigDecimal EXISTING_HOLD = new BigDecimal("125.00");
    private static final BigDecimal EXPECTED_AVAILABLE = new BigDecimal("875.00");
    private static final BigDecimal EXPECTED_HELD = new BigDecimal("125.00");
    private static final BigDecimal FAILED_BILL_AMOUNT = new BigDecimal("250.00");
    private static final BigDecimal REFUNDED_BILL_AMOUNT = new BigDecimal("150.00");
    private static final BigDecimal ELECTROCO_FEE = new BigDecimal("2.50");
    private static final Duration KAFKA_WAIT_TIMEOUT = Duration.ofSeconds(15);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private WalletService walletService;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private ReconciliationReportRepository reconciliationReportRepository;

    @Autowired
    private ReconciliationItemRepository reconciliationItemRepository;

    @Autowired
    private CustomUserDetailsService customUserDetailsService;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Clock clock;

    @Test
    void hardCase7_FailedAndRefundedPaymentsListedPaidInElectroCoSettlement_FlagsMismatchLeavesBalancesAndAuditsReview()
            throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String phoneDigits = (UUID.randomUUID().toString().replaceAll("[^0-9]", "") + "12345678")
                .substring(0, 8);
        LocalDate businessDate = LocalDate.of(2026, 12, 17);
        Instant paymentCreatedAt = businessDate.atTime(10, 0).atZone(CAIRO_ZONE).toInstant();

        Long electroCoBillerId = jdbcTemplate.queryForObject(
                "SELECT id FROM biller WHERE code = 'ELECTROCO' AND status = 'ACTIVE'",
                Long.class
        );
        Long electroCoServiceId = jdbcTemplate.queryForObject(
                "SELECT id FROM service WHERE biller_id = ? AND status = 'ACTIVE' ORDER BY id ASC LIMIT 1",
                Long.class,
                electroCoBillerId
        );
        assertThat(electroCoBillerId).isNotNull();
        assertThat(electroCoServiceId).isNotNull();

        Customer customer = walletService.createCustomerAccount(
                "Hard Case 7 Customer",
                "015" + phoneDigits,
                "hardcase7-" + suffix + "@paylink.test",
                DEMO_BCRYPT_HASH,
                PreferredLanguage.EN
        );
        TopUpResponse funded = walletService.topUpByCard(
                customer.getId(),
                new CardTopUpRequest(INITIAL_TOPUP, DEMO_CARD_NUMBER, false)
        );
        Long walletId = funded.walletId();
        walletService.holdFunds(
                walletId,
                null,
                customer.getId(),
                EXISTING_HOLD,
                "Pre-existing hold before Hard Case #7 reconciliation"
        );

        WalletBalanceDto balanceBefore = walletService.getBalance(walletId);
        assertThat(balanceBefore.availableBalance()).isEqualByComparingTo(EXPECTED_AVAILABLE);
        assertThat(balanceBefore.heldBalance()).isEqualByComparingTo(EXPECTED_HELD);

        Payment failedPayment = paymentRepository.save(Payment.builder()
                .reference("PAY-HC7-FAIL-" + suffix)
                .customerId(customer.getId())
                .fundingWalletId(walletId)
                .billerId(electroCoBillerId)
                .serviceId(electroCoServiceId)
                .inputValues(Map.of("meterNumber", "10000001"))
                .billAmount(FAILED_BILL_AMOUNT)
                .serviceFee(ELECTROCO_FEE)
                .totalAmount(FAILED_BILL_AMOUNT.add(ELECTROCO_FEE))
                .state(PaymentStatus.FAILED)
                .failureReason("ElectroCo rejected payment")
                .createdAt(paymentCreatedAt)
                .build());

        Payment refundedPayment = paymentRepository.save(Payment.builder()
                .reference("PAY-HC7-REF-" + suffix)
                .customerId(customer.getId())
                .fundingWalletId(walletId)
                .billerId(electroCoBillerId)
                .serviceId(electroCoServiceId)
                .inputValues(Map.of("meterNumber", "10000002"))
                .billAmount(REFUNDED_BILL_AMOUNT)
                .serviceFee(ELECTROCO_FEE)
                .totalAmount(REFUNDED_BILL_AMOUNT.add(ELECTROCO_FEE))
                .state(PaymentStatus.REFUNDED)
                .failureReason("ElectroCo refused payment and hold was released")
                .createdAt(paymentCreatedAt.plusSeconds(300))
                .build());

        int walletLedgerCountBefore = countLedgerEntriesForWallet(walletId);
        assertThat(countLedgerEntriesForPayment(failedPayment.getId())).isZero();
        assertThat(countLedgerEntriesForPayment(refundedPayment.getId())).isZero();

        String electroCoCsv = "reference,biller_reference,meter_number,amount,currency,status,paid_at\n"
                + failedPayment.getReference() + ",ELC-HC7-F-" + suffix
                + ",10000001,250.00,EGP,SUCCESS,2026-12-17T10:00:00Z\n"
                + refundedPayment.getReference() + ",ELC-HC7-R-" + suffix
                + ",10000002,150.00,EGP,SUCCESS,2026-12-17T10:05:00Z\n";

        CustomUserDetails supportPrincipal =
                (CustomUserDetails) customUserDetailsService.loadUserByUsername(SUPPORT_PHONE);
        Long supportUserId = supportPrincipal.getUserId();
        String supportJwt = jwtTokenProvider.generateAccessToken(supportPrincipal);

        RunReconciliationRequest runRequest = new RunReconciliationRequest(
                electroCoBillerId,
                businessDate,
                electroCoCsv,
                "electroco-" + businessDate + ".csv",
                "CSV"
        );

        MvcResult runResult = mockMvc.perform(post("/api/v1/reconciliation/run")
                        .header("Authorization", "Bearer " + supportJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(runRequest)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.recordCount").value(2))
                .andReturn();

        JsonNode runJson = objectMapper.readTree(runResult.getResponse().getContentAsString());
        Long settlementFileId = runJson.path("settlementFileId").asLong();
        assertThat(settlementFileId).isPositive();

        // Wait for @KafkaListener(topics = "paylink.reconciliation-events", groupId = "paylink-reconciliation")
        ReconciliationReport report = awaitReportWithItems(settlementFileId, 2);
        List<ReconciliationItem> items = reconciliationItemRepository.findByReportIdOrderByIdAsc(report.getId());

        assertThat(report.getMismatchCount()).isGreaterThanOrEqualTo(2);

        ReconciliationItem failedItem = findItemByReference(items, failedPayment.getReference());
        ReconciliationItem refundedItem = findItemByReference(items, refundedPayment.getReference());

        assertThat(failedItem.getReviewStatus()).isEqualTo(ReviewStatus.OPEN);
        assertThat(failedItem.getDiscrepancyType()).isEqualTo(ReconciliationService.DISCREPANCY_STATUS_MISMATCH);
        assertThat(failedItem.getInternalStatus()).isEqualTo(PaymentStatus.FAILED.name());
        assertThat(failedItem.getBillerStatus()).isEqualTo("SUCCESS");
        assertThat(failedItem.getInternalAmount()).isEqualByComparingTo(FAILED_BILL_AMOUNT);
        assertThat(failedItem.getBillerAmount()).isEqualByComparingTo(FAILED_BILL_AMOUNT);

        assertThat(refundedItem.getReviewStatus()).isEqualTo(ReviewStatus.OPEN);
        assertThat(refundedItem.getDiscrepancyType()).isEqualTo(ReconciliationService.DISCREPANCY_STATUS_MISMATCH);
        assertThat(refundedItem.getInternalStatus()).isEqualTo(PaymentStatus.REFUNDED.name());
        assertThat(refundedItem.getBillerStatus()).isEqualTo("SUCCESS");
        assertThat(refundedItem.getInternalAmount()).isEqualByComparingTo(REFUNDED_BILL_AMOUNT);
        assertThat(refundedItem.getBillerAmount()).isEqualByComparingTo(REFUNDED_BILL_AMOUNT);

        // Verify payment statuses were not altered (FAILED stays FAILED, REFUNDED stays REFUNDED)
        assertThat(paymentRepository.findById(failedPayment.getId()).orElseThrow().getState())
                .isEqualTo(PaymentStatus.FAILED);
        assertThat(paymentRepository.findById(refundedPayment.getId()).orElseThrow().getState())
                .isEqualTo(PaymentStatus.REFUNDED);

        // Verify wallet balances and immutable ledger were NOT modified
        assertWalletAndPaymentLedgersUnchanged(
                walletId,
                walletLedgerCountBefore,
                failedPayment.getId(),
                refundedPayment.getId()
        );

        // Verify Support can fetch the report through GET /api/v1/reconciliation/reports/{id}
        mockMvc.perform(get("/api/v1/reconciliation/reports/{id}", report.getId())
                        .header("Authorization", "Bearer " + supportJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(report.getId()))
                .andExpect(jsonPath("$.items.length()").value(items.size()));

        // Support reviews the FAILED discrepancy item via PATCH /api/v1/reconciliation/items/{itemId}/review
        String reviewNote = "Confirmed with ElectroCo ops; manual settlement follow-up opened";
        Instant beforeReview = clock.instant().minusSeconds(1);

        mockMvc.perform(patch("/api/v1/reconciliation/items/{itemId}/review", failedItem.getId())
                        .header("Authorization", "Bearer " + supportJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ReviewReconciliationItemRequest(reviewNote))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(failedItem.getId()))
                .andExpect(jsonPath("$.reviewStatus").value(ReviewStatus.REVIEWED.name()))
                .andExpect(jsonPath("$.reviewedBy").value(supportUserId))
                .andExpect(jsonPath("$.reviewNote").value(reviewNote))
                .andExpect(jsonPath("$.reviewedAt").isNotEmpty());

        Instant afterReview = clock.instant().plusSeconds(1);

        ReconciliationItem reviewedItem = reconciliationItemRepository.findById(failedItem.getId()).orElseThrow();
        assertThat(reviewedItem.getReviewStatus()).isEqualTo(ReviewStatus.REVIEWED);
        assertThat(reviewedItem.getReviewedBy()).isEqualTo(supportUserId);
        assertThat(reviewedItem.getReviewNote()).isEqualTo(reviewNote);
        assertThat(reviewedItem.getReviewedAt()).isNotNull().isBetween(beforeReview, afterReview);

        List<Map<String, Object>> auditRows = jdbcTemplate.queryForList(
                "SELECT user_id, action, entity_type, entity_id, reason, created_at "
                        + "FROM audit_log "
                        + "WHERE entity_type = 'RECONCILIATION_ITEM' AND entity_id = ? "
                        + "AND action = 'RECONCILIATION_ITEM_REVIEWED'",
                failedItem.getId()
        );
        assertThat(auditRows).hasSize(1);
        Map<String, Object> auditRow = auditRows.getFirst();
        assertThat(((Number) auditRow.get("user_id")).longValue()).isEqualTo(supportUserId);
        assertThat(auditRow.get("reason")).isEqualTo(reviewNote);
        assertThat(auditRow.get("created_at")).isNotNull();

        // Balances and payment states remain completely unchanged after Support review
        assertWalletAndPaymentLedgersUnchanged(
                walletId,
                walletLedgerCountBefore,
                failedPayment.getId(),
                refundedPayment.getId()
        );
        assertThat(paymentRepository.findById(failedPayment.getId()).orElseThrow().getState())
                .isEqualTo(PaymentStatus.FAILED);
        assertThat(paymentRepository.findById(refundedPayment.getId()).orElseThrow().getState())
                .isEqualTo(PaymentStatus.REFUNDED);
    }

    private ReconciliationReport awaitReportWithItems(Long settlementFileId, int minItems)
            throws InterruptedException {
        long deadline = System.nanoTime() + KAFKA_WAIT_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            Optional<ReconciliationReport> reportOpt =
                    reconciliationReportRepository.findBySettlementFileId(settlementFileId);
            if (reportOpt.isPresent()) {
                ReconciliationReport report = reportOpt.get();
                List<ReconciliationItem> items =
                        reconciliationItemRepository.findByReportIdOrderByIdAsc(report.getId());
                if (items.size() >= minItems) {
                    return report;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for Kafka reconciliation report for settlementFileId="
                + settlementFileId);
    }

    private ReconciliationItem findItemByReference(List<ReconciliationItem> items, String reference) {
        return items.stream()
                .filter(item -> reference.equals(item.getPaymentReference()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing ReconciliationItem for reference " + reference));
    }

    private void assertWalletAndPaymentLedgersUnchanged(
            Long walletId,
            int expectedWalletLedgerCount,
            Long failedPaymentId,
            Long refundedPaymentId
    ) {
        WalletBalanceDto balance = walletService.getBalance(walletId);
        assertThat(balance.availableBalance()).isEqualByComparingTo(EXPECTED_AVAILABLE);
        assertThat(balance.heldBalance()).isEqualByComparingTo(EXPECTED_HELD);

        assertThat(countLedgerEntriesForWallet(walletId)).isEqualTo(expectedWalletLedgerCount);
        assertThat(countLedgerEntriesForPayment(failedPaymentId)).isZero();
        assertThat(countLedgerEntriesForPayment(refundedPaymentId)).isZero();

        BigDecimal ledgerAvailable = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0.00) FROM ledger_entry "
                        + "WHERE wallet_id = ? AND balance_type = 'AVAILABLE'",
                BigDecimal.class,
                walletId
        );
        BigDecimal ledgerHeld = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0.00) FROM ledger_entry "
                        + "WHERE wallet_id = ? AND balance_type = 'HELD'",
                BigDecimal.class,
                walletId
        );
        assertThat(ledgerAvailable).isEqualByComparingTo(EXPECTED_AVAILABLE);
        assertThat(ledgerHeld).isEqualByComparingTo(EXPECTED_HELD);
    }

    private int countLedgerEntriesForWallet(Long walletId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entry WHERE wallet_id = ?",
                Integer.class,
                walletId
        );
        return count != null ? count : 0;
    }

    private int countLedgerEntriesForPayment(Long paymentId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entry WHERE payment_id = ?",
                Integer.class,
                paymentId
        );
        return count != null ? count : 0;
    }
}
