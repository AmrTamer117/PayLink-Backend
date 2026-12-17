package com.paylink.reconciliation.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.kafka.KafkaTopics;
import com.paylink.common.model.BillerResult;
import com.paylink.common.service.AuditService;
import com.paylink.common.service.ConfigurationService;
import com.paylink.integration.adapter.AquaCoAdapter;
import com.paylink.integration.adapter.ElectroCoAdapter;
import com.paylink.integration.adapter.TopUpNetAdapter;
import com.paylink.integration.dto.SettlementRecord;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.service.PaymentService;
import com.paylink.reconciliation.dto.ReconciliationItemResponse;
import com.paylink.reconciliation.dto.ReconciliationReportResponse;
import com.paylink.reconciliation.event.ReconciliationRequestedEvent;
import com.paylink.reconciliation.model.ReconciliationItem;
import com.paylink.reconciliation.model.ReconciliationReport;
import com.paylink.reconciliation.model.ReviewStatus;
import com.paylink.reconciliation.model.SettlementFile;
import com.paylink.reconciliation.model.SettlementFileStatus;
import com.paylink.reconciliation.repository.ReconciliationItemRepository;
import com.paylink.reconciliation.repository.ReconciliationReportRepository;
import com.paylink.reconciliation.repository.SettlementFileRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Sort;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReconciliationServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-17T02:00:00Z");
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2026, 12, 16);

    @Mock
    private SettlementFileRepository settlementFileRepository;

    @Mock
    private ReconciliationReportRepository reconciliationReportRepository;

    @Mock
    private ReconciliationItemRepository reconciliationItemRepository;

    @Mock
    private CatalogService catalogService;

    @Mock
    private BillerGatewayService billerGatewayService;

    @Mock
    private PaymentService paymentService;

    @Mock
    private AuditService auditService;

    @Mock
    private KafkaTemplate<String, ReconciliationRequestedEvent> kafkaTemplate;

    @Mock
    private ConfigurationService configurationService;

    private ReconciliationService reconciliationService;
    private ElectroCoAdapter electroCoAdapter;
    private AquaCoAdapter aquaCoAdapter;
    private TopUpNetAdapter topUpNetAdapter;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        reconciliationService = new ReconciliationService(
                settlementFileRepository,
                reconciliationReportRepository,
                reconciliationItemRepository,
                catalogService,
                billerGatewayService,
                paymentService,
                auditService,
                kafkaTemplate,
                clock
        );
        ObjectMapper objectMapper = new ObjectMapper();
        electroCoAdapter = new ElectroCoAdapter(configurationService, objectMapper, "http://localhost:8081");
        aquaCoAdapter = new AquaCoAdapter(configurationService, "http://localhost:8082");
        topUpNetAdapter = new TopUpNetAdapter(configurationService, objectMapper, "http://localhost:8083");

        lenient().when(settlementFileRepository.save(any(SettlementFile.class))).thenAnswer(inv -> {
            SettlementFile file = inv.getArgument(0);
            if (file.getId() == null) {
                file.setId(100L);
            }
            return file;
        });
    }

    @AfterEach
    void clearTransactionSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    // =========================================================================
    // Malformed Settlement Files (FAILED status, 0 mutations, OQ-59)
    // =========================================================================

    @Test
    void submitSettlement_BlankOrNullContent_PersistsFailedWithZeroMutationsAndAudits() {
        Biller electroCo = biller(1L, "ELECTROCO");
        when(catalogService.getActiveBiller(1L)).thenReturn(electroCo);
        when(settlementFileRepository.findByBillerIdAndBusinessDate(1L, BUSINESS_DATE)).thenReturn(Optional.empty());

        SettlementFile result = reconciliationService.submitSettlement(1L, BUSINESS_DATE, "   ");

        assertThat(result.getStatus()).isEqualTo(SettlementFileStatus.FAILED);
        assertThat(result.getRecordCount()).isZero();
        assertThat(result.getFileType()).isEqualTo("CSV");
        assertThat(result.getFileName()).isEqualTo("electroco-settlement-2026-12-16");
        assertThat(result.getErrorMessage()).contains("must not be empty");
        assertThat(result.getProcessedAt()).isEqualTo(FIXED_NOW);

        verify(auditService).record(
                isNull(), eq("SETTLEMENT_FILE_FAILED"), eq("SETTLEMENT_FILE"), eq(100L),
                isNull(), anyMap(), anyString()
        );
        verifyNoInteractions(kafkaTemplate, paymentService, reconciliationReportRepository, reconciliationItemRepository);
    }

    @Test
    void submitSettlement_CorruptedCsvJsonXmlAndNegativeAmounts_AllPersistFailedWithZeroMutations() {
        Biller electroCo = biller(1L, "ELECTROCO");
        Biller aquaCo = biller(2L, "AQUACO");
        Biller topUpNet = biller(3L, "TOPUPNET");
        when(catalogService.getActiveBiller(1L)).thenReturn(electroCo);
        when(catalogService.getActiveBiller(2L)).thenReturn(aquaCo);
        when(catalogService.getActiveBiller(3L)).thenReturn(topUpNet);
        when(settlementFileRepository.findByBillerIdAndBusinessDate(any(), eq(BUSINESS_DATE)))
                .thenReturn(Optional.empty());

        when(billerGatewayService.parseSettlementFile(eq("ELECTROCO"), anyString()))
                .thenAnswer(inv -> electroCoAdapter.parseSettlementFile(inv.getArgument(1)));
        when(billerGatewayService.parseSettlementFile(eq("AQUACO"), anyString()))
                .thenAnswer(inv -> aquaCoAdapter.parseSettlementFile(inv.getArgument(1)));
        when(billerGatewayService.parseSettlementFile(eq("TOPUPNET"), anyString()))
                .thenAnswer(inv -> topUpNetAdapter.parseSettlementFile(inv.getArgument(1)));

        // 1. Corrupted CSV (missing columns + negative amount)
        SettlementFile badCsv = reconciliationService.submitSettlement(
                1L, BUSINESS_DATE, "reference,biller_reference\nONLY-TWO-COLS,ELC-1"
        );
        SettlementFile negativeCsv = reconciliationService.submitSettlement(
                1L, BUSINESS_DATE,
                "reference,biller_reference,meter_number,amount,currency,status,paid_at\n"
                        + "PAY-1,ELC-1,10000001,-50.00,EGP,SUCCESS,2026-12-16T10:00:00Z"
        );

        // 2. Malformed XML + negative amount XML
        SettlementFile brokenXml = reconciliationService.submitSettlement(
                2L, BUSINESS_DATE, "<AquaCoSettlementReport><unclosed>"
        );
        SettlementFile negativeXml = reconciliationService.submitSettlement(
                2L, BUSINESS_DATE,
                "<AquaCoSettlementReport><Transaction><ExternalTxnId>PAY-AQ-1</ExternalTxnId>"
                        + "<PaidAmount>-20.00</PaidAmount></Transaction></AquaCoSettlementReport>"
        );

        // 3. Broken JSON + missing transactions array + non-numeric amount JSON
        SettlementFile brokenJson = reconciliationService.submitSettlement(
                3L, BUSINESS_DATE, "{not-valid-json"
        );
        SettlementFile missingArrayJson = reconciliationService.submitSettlement(
                3L, BUSINESS_DATE, "{\"billerCode\":\"TOPUPNET\"}"
        );
        SettlementFile badAmountJson = reconciliationService.submitSettlement(
                3L, BUSINESS_DATE, "{\"transactions\":[{\"reference\":\"PAY-T1\",\"amount\":\"abc\"}]}"
        );

        for (SettlementFile failed : List.of(
                badCsv, negativeCsv, brokenXml, negativeXml, brokenJson, missingArrayJson, badAmountJson
        )) {
            assertThat(failed.getStatus()).isEqualTo(SettlementFileStatus.FAILED);
            assertThat(failed.getRecordCount()).isZero();
            assertThat(failed.getErrorMessage()).isNotBlank();
        }
        assertThat(brokenXml.getFileType()).isEqualTo("XML");
        assertThat(brokenJson.getFileType()).isEqualTo("JSON");

        verifyNoInteractions(kafkaTemplate, paymentService, reconciliationReportRepository, reconciliationItemRepository);
    }

    @Test
    void submitSettlement_ParserThrowsBlankOrOverlongError_TruncatesAndUsesFallbackMessage() {
        Biller unknownCodeBiller = biller(9L, "GASCO");
        when(catalogService.getActiveBiller(9L)).thenReturn(unknownCodeBiller);
        when(settlementFileRepository.findByBillerIdAndBusinessDate(9L, BUSINESS_DATE)).thenReturn(Optional.empty());
        when(billerGatewayService.parseSettlementFile(eq("GASCO"), eq("bad-1")))
                .thenThrow(new RuntimeException("   "));
        when(billerGatewayService.parseSettlementFile(eq("GASCO"), eq("bad-2")))
                .thenThrow(new RuntimeException("X".repeat(2500)));

        SettlementFile blankErr = reconciliationService.submitSettlement(9L, BUSINESS_DATE, "bad-1");
        SettlementFile longErr = reconciliationService.submitSettlement(9L, BUSINESS_DATE, "bad-2");

        assertThat(blankErr.getFileType()).isEqualTo("SETTLEMENT");
        assertThat(blankErr.getErrorMessage()).isEqualTo("Malformed settlement file");
        assertThat(longErr.getErrorMessage()).hasSize(2000);
    }

    @Test
    void submitSettlement_NullBillerIdOrBusinessDate_ThrowsInvalidRequest() {
        assertThatThrownBy(() -> reconciliationService.submitSettlement(null, BUSINESS_DATE, "csv"))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("billerId");
        assertThatThrownBy(() -> reconciliationService.submitSettlement(1L, null, "csv"))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("businessDate");
    }

    // =========================================================================
    // Missing Settlement Files (MISSING status, 0 mutations)
    // =========================================================================

    @Test
    void recordMissingSettlement_PersistsMissingStatusWithZeroMutationsAndAudits() {
        Biller electroCo = biller(1L, "ELECTROCO");
        when(catalogService.getActiveBiller(1L)).thenReturn(electroCo);
        when(settlementFileRepository.findByBillerIdAndBusinessDate(1L, BUSINESS_DATE)).thenReturn(Optional.empty());

        SettlementFile missing = reconciliationService.recordMissingSettlement(
                1L, BUSINESS_DATE, "HTTP 404: settlement file unavailable from ElectroCo"
        );

        assertThat(missing.getStatus()).isEqualTo(SettlementFileStatus.MISSING);
        assertThat(missing.getRecordCount()).isZero();
        assertThat(missing.getChecksum()).isNull();
        assertThat(missing.getFileType()).isEqualTo("CSV");
        assertThat(missing.getErrorMessage()).contains("HTTP 404");
        assertThat(missing.getProcessedAt()).isEqualTo(FIXED_NOW);

        verify(auditService).record(
                isNull(), eq("SETTLEMENT_FILE_MISSING"), eq("SETTLEMENT_FILE"), eq(100L),
                isNull(), anyMap(), eq("HTTP 404: settlement file unavailable from ElectroCo")
        );
        verifyNoInteractions(kafkaTemplate, paymentService, reconciliationReportRepository, reconciliationItemRepository);

        // Blank reason falls back to default message; null args rejected
        SettlementFile defaultMissing = reconciliationService.recordMissingSettlement(1L, BUSINESS_DATE, "  ");
        assertThat(defaultMissing.getStatus()).isEqualTo(SettlementFileStatus.MISSING);
        assertThat(defaultMissing.getErrorMessage()).contains("ELECTROCO").contains("2026-12-16");

        assertThatThrownBy(() -> reconciliationService.recordMissingSettlement(null, BUSINESS_DATE, "404"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> reconciliationService.recordMissingSettlement(1L, null, "404"))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void processReconciliation_NullMissingOrFailedOrMissingStatusFile_SkipsWithZeroMutations() {
        assertThat(reconciliationService.processReconciliation(null)).isNull();
        assertThat(reconciliationService.processReconciliation(
                new ReconciliationRequestedEvent(null, 1L, "ELECTROCO", BUSINESS_DATE, List.of())
        )).isNull();

        when(settlementFileRepository.findById(404L)).thenReturn(Optional.empty());
        assertThat(reconciliationService.processReconciliation(
                new ReconciliationRequestedEvent(404L, 1L, "ELECTROCO", BUSINESS_DATE, List.of())
        )).isNull();

        SettlementFile failedFile = SettlementFile.builder()
                .id(101L).billerId(1L).businessDate(BUSINESS_DATE).status(SettlementFileStatus.FAILED).build();
        when(settlementFileRepository.findById(101L)).thenReturn(Optional.of(failedFile));
        assertThat(reconciliationService.processReconciliation(
                new ReconciliationRequestedEvent(101L, 1L, "ELECTROCO", BUSINESS_DATE, List.of())
        )).isNull();

        SettlementFile missingFile = SettlementFile.builder()
                .id(102L).billerId(1L).businessDate(BUSINESS_DATE).status(SettlementFileStatus.MISSING).build();
        when(settlementFileRepository.findById(102L)).thenReturn(Optional.of(missingFile));
        assertThat(reconciliationService.processReconciliation(
                new ReconciliationRequestedEvent(102L, 1L, "ELECTROCO", BUSINESS_DATE, List.of())
        )).isNull();

        verifyNoInteractions(paymentService, reconciliationReportRepository, reconciliationItemRepository);
    }

    // =========================================================================
    // Worker Matching, Resolution & Discrepancy Logic
    // =========================================================================

    @Test
    void processReconciliation_ResolvesUnknownsMatchesCompletedAndFlagsStatusAmountAndMissingInPayLink() {
        SettlementFile file = SettlementFile.builder()
                .id(200L).billerId(1L).businessDate(BUSINESS_DATE).status(SettlementFileStatus.PROCESSED).build();
        when(settlementFileRepository.findById(200L)).thenReturn(Optional.of(file));
        when(reconciliationReportRepository.findBySettlementFileId(200L)).thenReturn(Optional.empty());
        when(reconciliationReportRepository.save(any(ReconciliationReport.class))).thenAnswer(inv -> {
            ReconciliationReport r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(50L);
            }
            return r;
        });

        PaymentResponse unknownPaid = payment(1L, "PAY-UNK-PAID", new BigDecimal("100.00"), PaymentStatus.UNKNOWN);
        PaymentResponse unknownAbsent = payment(2L, "PAY-UNK-ABSENT", new BigDecimal("80.00"), PaymentStatus.UNKNOWN);
        PaymentResponse completedMatched = payment(3L, "PAY-OK", new BigDecimal("200.00"), PaymentStatus.COMPLETED);
        PaymentResponse completedAmtDiff = payment(4L, "PAY-AMT-DIFF", new BigDecimal("100.00"), PaymentStatus.COMPLETED);
        PaymentResponse failedPaid = payment(5L, "PAY-FAIL-PAID", new BigDecimal("150.00"), PaymentStatus.FAILED);
        PaymentResponse refundedPaid = payment(6L, "PAY-REF-PAID", new BigDecimal("90.00"), PaymentStatus.REFUNDED);

        when(paymentService.findPaymentsForDate(1L, BUSINESS_DATE)).thenReturn(List.of(
                unknownPaid, unknownAbsent, completedMatched, completedAmtDiff, failedPaid, refundedPaid
        ));

        List<SettlementRecord> records = List.of(
                record("PAY-UNK-PAID", "ELC-1", "100.00", BillerResult.SUCCESS),
                record("PAY-OK", "ELC-3", "200.00", BillerResult.SUCCESS),
                record("PAY-AMT-DIFF", "ELC-4", "175.00", BillerResult.SUCCESS),
                record("PAY-FAIL-PAID", "ELC-5", "150.00", BillerResult.SUCCESS),
                record("PAY-REF-PAID", "ELC-6", "90.00", BillerResult.SUCCESS),
                record("PAY-GHOST-999", "ELC-999", "300.00", BillerResult.SUCCESS),
                // Failed settlement row should NOT be indexed as paid
                record("PAY-UNK-ABSENT", "ELC-2", "80.00", BillerResult.FAILED)
        );

        ReconciliationReport report = reconciliationService.processReconciliation(
                new ReconciliationRequestedEvent(200L, 1L, "ELECTROCO", BUSINESS_DATE, records)
        );

        // Matched: PAY-UNK-PAID (resolved SUCCESS) + PAY-OK (COMPLETED exact match) = 2
        // Missing: PAY-UNK-ABSENT (resolved FAILED -> REFUNDED) = 1
        // Mismatches: PAY-AMT-DIFF (AMOUNT_MISMATCH) + PAY-FAIL-PAID & PAY-REF-PAID (STATUS_MISMATCH)
        //             + PAY-GHOST-999 (MISSING_IN_PAYLINK) = 4
        assertThat(report.getMatchedCount()).isEqualTo(2);
        assertThat(report.getMissingCount()).isEqualTo(1);
        assertThat(report.getMismatchCount()).isEqualTo(4);

        // Only the 2 UNKNOWN payments should trigger PaymentService.resolveFromCallbackOrRecon
        verify(paymentService).resolveFromCallbackOrRecon(
                eq("PAY-UNK-PAID"), eq(BillerResult.SUCCESS), anyString(), eq("ELC-1"), isNull()
        );
        verify(paymentService).resolveFromCallbackOrRecon(
                eq("PAY-UNK-ABSENT"), eq(BillerResult.FAILED), anyString(), isNull(), isNull()
        );
        verify(paymentService, times(2))
                .resolveFromCallbackOrRecon(anyString(), any(), anyString(), any(), any());

        ArgumentCaptor<ReconciliationItem> itemCaptor = ArgumentCaptor.forClass(ReconciliationItem.class);
        verify(reconciliationItemRepository, times(4)).save(itemCaptor.capture());
        List<ReconciliationItem> savedItems = itemCaptor.getAllValues();

        assertThat(savedItems).allSatisfy(item -> assertThat(item.getReviewStatus()).isEqualTo(ReviewStatus.OPEN));
        assertThat(savedItems).extracting(ReconciliationItem::getDiscrepancyType)
                .containsExactlyInAnyOrder(
                        ReconciliationService.DISCREPANCY_AMOUNT_MISMATCH,
                        ReconciliationService.DISCREPANCY_STATUS_MISMATCH,
                        ReconciliationService.DISCREPANCY_STATUS_MISMATCH,
                        ReconciliationService.DISCREPANCY_MISSING_IN_PAYLINK
                );

        ReconciliationItem ghostItem = savedItems.stream()
                .filter(i -> "PAY-GHOST-999".equals(i.getPaymentReference())).findFirst().orElseThrow();
        assertThat(ghostItem.getPaymentId()).isNull();
        assertThat(ghostItem.getInternalStatus()).isEqualTo("NOT_FOUND");
        assertThat(ghostItem.getBillerAmount()).isEqualByComparingTo("300.00");

        verify(auditService).record(
                isNull(), eq("RECONCILIATION_COMPLETED"), eq("RECONCILIATION_REPORT"), eq(50L),
                isNull(), anyMap(), anyString()
        );
    }

    @Test
    void processReconciliation_IdempotentRedelivery_DoesNotDuplicateExistingDiscrepancyItems() {
        SettlementFile file = SettlementFile.builder()
                .id(201L).billerId(1L).businessDate(BUSINESS_DATE).status(SettlementFileStatus.PROCESSED).build();
        ReconciliationReport existingReport = ReconciliationReport.builder()
                .id(51L).settlementFileId(201L).businessDate(BUSINESS_DATE).build();

        when(settlementFileRepository.findById(201L)).thenReturn(Optional.of(file));
        when(reconciliationReportRepository.findBySettlementFileId(201L)).thenReturn(Optional.of(existingReport));
        when(reconciliationReportRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(paymentService.findPaymentsForDate(1L, BUSINESS_DATE)).thenReturn(List.of(
                payment(5L, "PAY-FAIL-DUP", new BigDecimal("150.00"), PaymentStatus.FAILED)
        ));
        when(reconciliationItemRepository.existsByReportIdAndPaymentReferenceAndDiscrepancyType(
                51L, "PAY-FAIL-DUP", ReconciliationService.DISCREPANCY_STATUS_MISMATCH
        )).thenReturn(true);
        when(reconciliationItemRepository.existsByReportIdAndPaymentReferenceAndDiscrepancyType(
                51L, "PAY-GHOST-DUP", ReconciliationService.DISCREPANCY_MISSING_IN_PAYLINK
        )).thenReturn(true);

        reconciliationService.processReconciliation(new ReconciliationRequestedEvent(
                201L, 1L, "ELECTROCO", BUSINESS_DATE,
                List.of(
                        record("PAY-FAIL-DUP", "ELC-5", "150.00", BillerResult.SUCCESS),
                        record("PAY-GHOST-DUP", "ELC-9", "50.00", BillerResult.SUCCESS)
                )
        ));

        verify(reconciliationItemRepository, never()).save(any());
        verify(paymentService, never()).resolveFromCallbackOrRecon(any(), any(), any(), any(), any());
    }

    // =========================================================================
    // Kafka Post-Commit Publishing & Failure Isolation
    // =========================================================================

    @Test
    void submitSettlement_PublishesToKafkaAfterCommitAndIsolatesBrokerFailures() {
        Biller electroCo = biller(1L, "ELECTROCO");
        when(catalogService.getActiveBiller(1L)).thenReturn(electroCo);
        when(settlementFileRepository.findByBillerIdAndBusinessDate(1L, BUSINESS_DATE)).thenReturn(Optional.empty());
        when(billerGatewayService.parseSettlementFile(eq("ELECTROCO"), anyString())).thenReturn(null);
        when(kafkaTemplate.send(anyString(), anyString(), any(ReconciliationRequestedEvent.class)))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("async broker error")));

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        SettlementFile saved = reconciliationService.submitSettlement(1L, BUSINESS_DATE, "valid-empty");
        assertThat(saved.getStatus()).isEqualTo(SettlementFileStatus.PROCESSED);
        assertThat(saved.getRecordCount()).isZero();
        verify(kafkaTemplate, never()).send(anyString(), anyString(), any());

        TransactionSynchronizationUtils.triggerAfterCommit();
        verify(kafkaTemplate).send(eq(KafkaTopics.RECONCILIATION_EVENTS), eq("100"), any());

        // Outside transaction + synchronous Kafka runtime exception does not break ingestion
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        when(kafkaTemplate.send(anyString(), anyString(), any(ReconciliationRequestedEvent.class)))
                .thenThrow(new RuntimeException("Kafka unreachable"));

        assertThatCode(() -> reconciliationService.submitSettlement(1L, BUSINESS_DATE, "valid-2"))
                .doesNotThrowAnyException();
    }

    // =========================================================================
    // Reports & Support Review Service Methods
    // =========================================================================

    @Test
    void listReportsAndGetReport_ReturnReportsWithItemsAndThrow404WhenMissing() {
        ReconciliationReport r1 = ReconciliationReport.builder()
                .id(10L).settlementFileId(100L).businessDate(BUSINESS_DATE)
                .matchedCount(5).mismatchCount(1).missingCount(0).createdAt(FIXED_NOW).build();
        ReconciliationItem item = ReconciliationItem.builder()
                .id(7L).report(r1).paymentReference("PAY-1").discrepancyType("STATUS_MISMATCH")
                .reviewStatus(ReviewStatus.OPEN).build();

        when(reconciliationReportRepository.findAll(any(Sort.class))).thenReturn(List.of(r1));
        when(reconciliationReportRepository.findById(10L)).thenReturn(Optional.of(r1));
        when(reconciliationReportRepository.findById(999L)).thenReturn(Optional.empty());
        when(reconciliationItemRepository.findByReportIdOrderByIdAsc(10L)).thenReturn(List.of(item));

        List<ReconciliationReportResponse> all = reconciliationService.listReports();
        assertThat(all).hasSize(1);
        assertThat(all.get(0).id()).isEqualTo(10L);
        assertThat(all.get(0).items()).hasSize(1);

        ReconciliationReportResponse single = reconciliationService.getReport(10L);
        assertThat(single.matchedCount()).isEqualTo(5);

        assertThatThrownBy(() -> reconciliationService.getReport(999L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void reviewItem_UpdatesFieldsAndAudits_AndRejectsInvalidMissingOrAlreadyReviewedItems() {
        ReconciliationReport report = ReconciliationReport.builder().id(10L).build();
        ReconciliationItem openItem = ReconciliationItem.builder()
                .id(77L)
                .report(report)
                .paymentReference("PAY-ERR-1")
                .discrepancyType(ReconciliationService.DISCREPANCY_STATUS_MISMATCH)
                .reviewStatus(ReviewStatus.OPEN)
                .build();

        when(reconciliationItemRepository.findById(77L)).thenReturn(Optional.of(openItem));
        when(reconciliationItemRepository.save(any(ReconciliationItem.class))).thenAnswer(inv -> inv.getArgument(0));

        ReconciliationItemResponse reviewed = reconciliationService.reviewItem(
                77L, 5L, "  Verified with biller finance team  "
        );

        assertThat(reviewed.reviewStatus()).isEqualTo(ReviewStatus.REVIEWED);
        assertThat(reviewed.reviewedBy()).isEqualTo(5L);
        assertThat(reviewed.reviewNote()).isEqualTo("Verified with biller finance team");
        assertThat(reviewed.reviewedAt()).isEqualTo(FIXED_NOW);
        verify(auditService).record(
                eq(5L), eq("RECONCILIATION_ITEM_REVIEWED"), eq("RECONCILIATION_ITEM"), eq(77L),
                anyMap(), anyMap(), eq("Verified with biller finance team")
        );

        // Already reviewed -> 409 BusinessConflictException
        assertThatThrownBy(() -> reconciliationService.reviewItem(77L, 5L, "Second review"))
                .isInstanceOf(BusinessConflictException.class)
                .extracting(ex -> ((BusinessConflictException) ex).getErrorCode())
                .isEqualTo("RECONCILIATION_ITEM_ALREADY_REVIEWED");

        // Validation guards and 404
        assertThatThrownBy(() -> reconciliationService.reviewItem(77L, null, "Note"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> reconciliationService.reviewItem(77L, 5L, "   "))
                .isInstanceOf(InvalidRequestException.class);
        when(reconciliationItemRepository.findById(404L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> reconciliationService.reviewItem(404L, 5L, "Note"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    private Biller biller(Long id, String code) {
        return Biller.builder().id(id).code(code).name(code).build();
    }

    private PaymentResponse payment(Long id, String ref, BigDecimal billAmount, PaymentStatus state) {
        return new PaymentResponse(
                id, ref, 10L, 42L, 1L, 11L, Map.of(),
                billAmount, new BigDecimal("2.50"), billAmount.add(new BigDecimal("2.50")),
                "EGP", state, null, null, null, FIXED_NOW, FIXED_NOW
        );
    }

    private SettlementRecord record(String ref, String billerRef, String amount, BillerResult status) {
        return new SettlementRecord(
                "ELECTROCO", ref, billerRef, new BigDecimal(amount), "EGP", status, FIXED_NOW
        );
    }
}
