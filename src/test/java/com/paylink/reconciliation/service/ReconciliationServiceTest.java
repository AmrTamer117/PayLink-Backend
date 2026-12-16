package com.paylink.reconciliation.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.common.service.AuditService;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.model.PaymentTransition;
import com.paylink.reconciliation.model.ReconciliationReport;
import com.paylink.reconciliation.model.SettlementFile;
import com.paylink.reconciliation.model.SettlementFileStatus;
import com.paylink.reconciliation.repository.ReconciliationItemRepository;
import com.paylink.reconciliation.repository.ReconciliationReportRepository;
import com.paylink.reconciliation.repository.SettlementFileRepository;
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.LedgerEntry;
import com.paylink.wallet.model.Wallet;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReconciliationServiceTest {

    @Mock
    private EntityManager entityManager;
    @Mock
    private BillerRepository billerRepository;
    @Mock
    private SettlementFileRepository settlementFileRepository;
    @Mock
    private ReconciliationReportRepository reportRepository;
    @Mock
    private ReconciliationItemRepository itemRepository;
    @Mock
    private AuditService auditService;

    private ReconciliationService reconciliationService;

    @BeforeEach
    void setUp() {
        reconciliationService = new ReconciliationService(entityManager, billerRepository,
                settlementFileRepository, reportRepository, itemRepository,
                new SettlementCsvParser(), auditService);
    }

    @Test
    void missingUnknownPaymentIsFailedRefundedAndReportedWithBalancedLedgerEntries() {
        LocalDate businessDate = LocalDate.of(2025, 1, 15);
        SettlementFile file = settlementFile("""
                payment_reference,status,amount
                """, businessDate);
        Payment payment = payment(PaymentStatus.UNKNOWN);
        prepareFileAndPaymentQueries(file, List.of(payment));
        when(billerRepository.findById(1L)).thenReturn(
                java.util.Optional.of(Biller.builder().id(1L).build()));
        when(entityManager.find(Payment.class, 10L, LockModeType.PESSIMISTIC_WRITE))
                .thenReturn(payment);
        when(entityManager.find(Wallet.class, 20L, LockModeType.PESSIMISTIC_WRITE))
                .thenReturn(Wallet.builder().id(20L).build());
        prepareHeldBalanceQuery(new BigDecimal("50.00"));

        assertTrue(reconciliationService.processNextPendingFile());

        assertEquals(PaymentStatus.REFUNDED, payment.getState());
        assertEquals(2, payment.getTransitions().size());
        assertEquals(SettlementFileStatus.PROCESSED, file.getStatus());

        ArgumentCaptor<ReconciliationReport> reportCaptor =
                ArgumentCaptor.forClass(ReconciliationReport.class);
        verify(entityManager).persist(reportCaptor.capture());
        ReconciliationReport report = reportCaptor.getValue();
        assertEquals(1, report.getMissingCount());
        assertEquals("UNKNOWN_MISSING_FROM_FILE",
                report.getItems().getFirst().getDiscrepancyType());

        ArgumentCaptor<Object> persistedCaptor = ArgumentCaptor.forClass(Object.class);
        verify(entityManager, org.mockito.Mockito.atLeastOnce())
                .persist(persistedCaptor.capture());
        List<LedgerEntry> ledgerEntries = persistedCaptor.getAllValues().stream()
                .filter(LedgerEntry.class::isInstance)
                .map(LedgerEntry.class::cast)
                .toList();
        assertEquals(2, ledgerEntries.size());
        assertEquals(BalanceBucket.HELD, ledgerEntries.get(0).getBalanceType());
        assertEquals(new BigDecimal("-50.00"), ledgerEntries.get(0).getAmount());
        assertEquals(BalanceBucket.AVAILABLE, ledgerEntries.get(1).getBalanceType());
        assertEquals(new BigDecimal("50.00"), ledgerEntries.get(1).getAmount());
    }

    @Test
    void failedBillerStatusMismatchDoesNotChangeCompletedPayment() {
        SettlementFile file = settlementFile("""
                payment_reference,status,amount
                PAY-10,FAILED,10.00
                """, LocalDate.of(2025, 1, 15));
        Payment payment = payment(PaymentStatus.COMPLETED);
        prepareFileAndPaymentQueries(file, List.of(payment));
        when(billerRepository.findById(1L)).thenReturn(
                java.util.Optional.of(Biller.builder().id(1L).build()));

        assertTrue(reconciliationService.processNextPendingFile());

        assertEquals(PaymentStatus.COMPLETED, payment.getState());
        verify(entityManager, never()).find(eq(Payment.class), eq(10L), any(LockModeType.class));

        ArgumentCaptor<ReconciliationReport> reportCaptor =
                ArgumentCaptor.forClass(ReconciliationReport.class);
        verify(entityManager).persist(reportCaptor.capture());
        ReconciliationReport report = reportCaptor.getValue();
        assertEquals(1, report.getMismatchCount());
        assertEquals("STATUS_MISMATCH",
                report.getItems().getFirst().getDiscrepancyType());
        assertFalse(report.getItems().isEmpty());
    }

    @SuppressWarnings("unchecked")
    private void prepareFileAndPaymentQueries(SettlementFile file, List<Payment> payments) {
        TypedQuery<SettlementFile> pendingQuery = mock(TypedQuery.class);
        when(entityManager.createQuery(anyString(), eq(SettlementFile.class)))
                .thenReturn(pendingQuery);
        when(pendingQuery.setParameter(anyString(), any())).thenReturn(pendingQuery);
        when(pendingQuery.setMaxResults(1)).thenReturn(pendingQuery);
        when(pendingQuery.setLockMode(LockModeType.PESSIMISTIC_WRITE)).thenReturn(pendingQuery);
        when(pendingQuery.getResultList()).thenReturn(List.of(file));

        TypedQuery<Payment> paymentsQuery = mock(TypedQuery.class);
        when(entityManager.createQuery(anyString(), eq(Payment.class))).thenReturn(paymentsQuery);
        when(paymentsQuery.setParameter(anyString(), any())).thenReturn(paymentsQuery);
        when(paymentsQuery.getResultList()).thenReturn(payments);
    }

    @SuppressWarnings("unchecked")
    private void prepareHeldBalanceQuery(BigDecimal balance) {
        TypedQuery<BigDecimal> heldBalanceQuery = mock(TypedQuery.class);
        when(entityManager.createQuery(anyString(), eq(BigDecimal.class)))
                .thenReturn(heldBalanceQuery);
        when(heldBalanceQuery.setParameter(anyString(), any())).thenReturn(heldBalanceQuery);
        when(heldBalanceQuery.getSingleResult()).thenReturn(balance);
    }

    private SettlementFile settlementFile(String content, LocalDate businessDate) {
        return SettlementFile.builder()
                .id(100L)
                .billerId(1L)
                .businessDate(businessDate)
                .fileType("CSV")
                .status(SettlementFileStatus.RECEIVED)
                .sourceContent(content)
                .build();
    }

    private Payment payment(PaymentStatus status) {
        return Payment.builder()
                .id(10L)
                .reference("PAY-10")
                .billerId(1L)
                .fundingWalletId(20L)
                .billAmount(new BigDecimal("10.00"))
                .totalAmount(new BigDecimal("50.00"))
                .state(status)
                .createdAt(Instant.parse("2025-01-15T12:00:00Z"))
                .transitions(new ArrayList<>())
                .build();
    }
}
