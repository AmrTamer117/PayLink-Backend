package com.paylink.reconciliation.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.common.service.AuditService;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.model.PaymentTransition;
import com.paylink.reconciliation.dto.ReconciliationViews;
import com.paylink.reconciliation.model.ReconciliationItem;
import com.paylink.reconciliation.model.ReconciliationReport;
import com.paylink.reconciliation.model.ReviewStatus;
import com.paylink.reconciliation.model.SettlementFile;
import com.paylink.reconciliation.model.SettlementFileStatus;
import com.paylink.reconciliation.repository.ReconciliationItemRepository;
import com.paylink.reconciliation.repository.ReconciliationReportRepository;
import com.paylink.reconciliation.repository.SettlementFileRepository;
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.LedgerEntry;
import com.paylink.wallet.model.TransactionType;
import com.paylink.wallet.model.Wallet;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ReconciliationService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Africa/Cairo");
    private static final String SYSTEM_FAILURE_REASON =
            "Settlement file confirmed the payment was not received by the biller";

    private final EntityManager entityManager;
    private final BillerRepository billerRepository;
    private final SettlementFileRepository settlementFileRepository;
    private final ReconciliationReportRepository reportRepository;
    private final ReconciliationItemRepository itemRepository;
    private final SettlementCsvParser csvParser;
    private final AuditService auditService;

    @Transactional
    public ReconciliationViews.QueuedFileView enqueueSettlementFile(
            Long actorId, Long billerId, LocalDate businessDate, String fileName, String content) {
        if (!billerRepository.existsById(billerId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Biller not found");
        }

        String checksum = csvParser.checksum(content);
        SettlementFile file = settlementFileRepository
                .findByBillerAndDateForUpdate(billerId, businessDate)
                .orElseGet(() -> SettlementFile.builder()
                        .billerId(billerId)
                        .businessDate(businessDate)
                        .fileType("CSV")
                        .build());

        if (file.getStatus() == SettlementFileStatus.PROCESSED) {
            if (checksum.equals(file.getChecksum())) {
                return new ReconciliationViews.QueuedFileView(
                        file.getId(), billerId, businessDate, file.getFileName(), "PROCESSED");
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A different settlement file was already processed for this date");
        }
        if (file.getChecksum() != null && !checksum.equals(file.getChecksum())
                && file.getStatus() != SettlementFileStatus.FAILED
                && file.getStatus() != SettlementFileStatus.MISSING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A different settlement file is already queued or processed for this date");
        }
        file.setFileType("CSV");
        file.setFileName(fileName);
        file.setChecksum(checksum);
        file.setSourceContent(content);
        file.setStatus(SettlementFileStatus.RECEIVED);
        file.setErrorMessage(null);
        file.setProcessedAt(null);
        SettlementFile saved = settlementFileRepository.save(file);
        auditService.record(actorId, "SUBMIT_SETTLEMENT_FILE", "SETTLEMENT_FILE", saved.getId(),
                null,
                Map.of("billerId", billerId, "businessDate", businessDate.toString(),
                        "checksum", checksum, "status", saved.getStatus().name()),
                "Settlement file submitted for reconciliation");
        return new ReconciliationViews.QueuedFileView(
                saved.getId(), billerId, businessDate, fileName, "QUEUED");
    }

    @Transactional
    public boolean processNextPendingFile() {
        List<SettlementFile> pending = entityManager.createQuery(
                        "select file from SettlementFile file "
                                + "where file.status = :status order by file.createdAt",
                        SettlementFile.class)
                .setParameter("status", SettlementFileStatus.RECEIVED)
                .setMaxResults(1)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
        if (pending.isEmpty()) {
            return false;
        }

        SettlementFile file = pending.getFirst();
        List<SettlementRecord> records;
        try {
            records = csvParser.parse(file.getSourceContent());
        } catch (InvalidSettlementFileException exception) {
            file.setStatus(SettlementFileStatus.FAILED);
            file.setErrorMessage(exception.getMessage());
            file.setProcessedAt(Instant.now());
            file.setSourceContent(null);
            return true;
        }

        Biller biller = billerRepository.findById(file.getBillerId())
                .orElseThrow(() -> new IllegalStateException(
                        "Biller disappeared while processing its settlement file"));
        Instant start = file.getBusinessDate().atStartOfDay(BUSINESS_ZONE).toInstant();
        Instant end = file.getBusinessDate().plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant();
        List<Payment> payments = entityManager.createQuery(
                        "select payment from Payment payment "
                                + "where payment.billerId = :billerId "
                                + "and payment.createdAt >= :start and payment.createdAt < :end "
                                + "order by payment.createdAt, payment.id",
                        Payment.class)
                .setParameter("billerId", biller.getId())
                .setParameter("start", start)
                .setParameter("end", end)
                .getResultList();
        Map<String, Payment> paymentsByReference = payments.stream()
                .collect(Collectors.toMap(Payment::getReference, Function.identity()));

        ReconciliationReport report = ReconciliationReport.builder()
                .settlementFileId(file.getId())
                .businessDate(file.getBusinessDate())
                .items(new ArrayList<>())
                .build();
        Set<String> settlementReferences = new HashSet<>();
        int matched = 0;
        int mismatches = 0;

        for (SettlementRecord record : records) {
            settlementReferences.add(record.paymentReference());
            Payment payment = paymentsByReference.get(record.paymentReference());
            if (payment == null) {
                mismatches++;
                report.getItems().add(createItem(report, null, record, null,
                        null, "UNMATCHED_SETTLEMENT_RECORD"));
                continue;
            }

            PaymentStatus originalState = payment.getState();
            if (record.status().equals("FAILED")
                    && canResolveFailure(originalState)
                    && resolveUnknownOrSentAsFailed(payment.getId())) {
                matched++;
                continue;
            }

            boolean statusMatches = statusMatches(payment.getState(), record.status());
            boolean amountMatches = !"COMPLETED".equals(record.status())
                    || payment.getBillAmount().compareTo(record.amount()) == 0;
            if (statusMatches && amountMatches) {
                matched++;
            } else {
                mismatches++;
                report.getItems().add(createItem(report, payment.getId(), record,
                        originalState.name(), payment.getBillAmount(),
                        statusMatches ? "AMOUNT_MISMATCH" : "STATUS_MISMATCH"));
            }
        }

        int missing = 0;
        for (Payment payment : payments) {
            if (!isSentOrFinal(payment.getState())
                    || settlementReferences.contains(payment.getReference())) {
                continue;
            }
            missing++;
            PaymentStatus originalState = payment.getState();
            if (originalState == PaymentStatus.UNKNOWN) {
                resolveUnknownOrSentAsFailed(payment.getId());
            }
            report.getItems().add(createMissingItem(report, payment, originalState));
        }

        report.setMatchedCount(matched);
        report.setMismatchCount(mismatches);
        report.setMissingCount(missing);
        entityManager.persist(report);
        file.setStatus(SettlementFileStatus.PROCESSED);
        file.setRecordCount(records.size());
        file.setErrorMessage(null);
        file.setProcessedAt(Instant.now());
        file.setSourceContent(null);
        return true;
    }

    @Transactional
    public void markPriorDayFilesMissing() {
        LocalDate businessDate = LocalDate.now(BUSINESS_ZONE).minusDays(1);
        for (Biller biller : billerRepository.findAll()) {
            if (!settlementFileRepository.existsByBillerIdAndBusinessDate(
                    biller.getId(), businessDate)) {
                settlementFileRepository.save(SettlementFile.builder()
                        .billerId(biller.getId())
                        .fileType("CSV")
                        .businessDate(businessDate)
                        .status(SettlementFileStatus.MISSING)
                        .errorMessage("Settlement file was not received before the nightly cutoff")
                        .build());
            }
        }
    }

    @Transactional(readOnly = true)
    public ReconciliationViews.ReportView getReport(Long reportId) {
        ReconciliationReport report = reportRepository.findById(reportId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Reconciliation report not found"));
        return toReportView(report);
    }

    @Transactional(readOnly = true)
    public ReconciliationViews.SettlementFileView getSettlementFile(Long fileId) {
        SettlementFile file = settlementFileRepository.findById(fileId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Settlement file not found"));
        Long reportId = reportRepository.findBySettlementFileId(fileId)
                .map(ReconciliationReport::getId)
                .orElse(null);
        return new ReconciliationViews.SettlementFileView(file.getId(), file.getBillerId(),
                file.getBusinessDate(), file.getFileName(), file.getStatus().name(),
                file.getErrorMessage(), reportId, file.getProcessedAt());
    }

    @Transactional
    public ReconciliationViews.ItemView reviewItem(Long itemId, Long reviewerId, String note) {
        if (note == null || note.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Review note is required");
        }
        ReconciliationItem item = itemRepository.findByIdForUpdate(itemId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Reconciliation item not found"));
        if (item.getReviewStatus() != ReviewStatus.OPEN) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Reconciliation item has already been reviewed");
        }

        item.setReviewStatus(ReviewStatus.REVIEWED);
        item.setReviewedBy(reviewerId);
        item.setReviewNote(note.trim());
        item.setReviewedAt(Instant.now());
        auditService.record(reviewerId, "REVIEW_RECONCILIATION_ITEM",
                "RECONCILIATION_ITEM", itemId,
                Map.of("reviewStatus", ReviewStatus.OPEN.name()),
                Map.of("reviewStatus", ReviewStatus.REVIEWED.name(), "note", note.trim()),
                "Support reviewed settlement discrepancy");
        return toItemView(item);
    }

    private boolean resolveUnknownOrSentAsFailed(Long paymentId) {
        Payment payment = entityManager.find(Payment.class, paymentId, LockModeType.PESSIMISTIC_WRITE);
        if (payment == null || !canResolveFailure(payment.getState())) {
            return false;
        }

        PaymentStatus priorStatus = payment.getState();
        Instant failedAt = Instant.now();
        payment.setFailureReason(SYSTEM_FAILURE_REASON);
        payment.setNextRetryAt(null);
        payment.setState(PaymentStatus.FAILED);
        PaymentTransition failedTransition = transition(payment, priorStatus, PaymentStatus.FAILED,
                "RECONCILIATION_CONFIRMED_FAILURE", SYSTEM_FAILURE_REASON, failedAt);
        payment.getTransitions().add(failedTransition);
        entityManager.persist(failedTransition);

        Wallet wallet = entityManager.find(
                Wallet.class, payment.getFundingWalletId(), LockModeType.PESSIMISTIC_WRITE);
        if (wallet == null) {
            throw new IllegalStateException("Payment wallet was not found");
        }
        BigDecimal heldBalance = entityManager.createQuery(
                        "select coalesce(sum(entry.amount), 0) from LedgerEntry entry "
                                + "where entry.walletId = :walletId and entry.balanceType = :bucket",
                        BigDecimal.class)
                .setParameter("walletId", wallet.getId())
                .setParameter("bucket", BalanceBucket.HELD)
                .getSingleResult();
        if (heldBalance.compareTo(payment.getTotalAmount()) < 0) {
            throw new IllegalStateException(
                    "Held balance is insufficient to release the payment funds");
        }

        entityManager.persist(ledgerEntry(wallet.getId(), payment.getId(), BalanceBucket.HELD,
                payment.getTotalAmount().negate(), SYSTEM_FAILURE_REASON));
        entityManager.persist(ledgerEntry(wallet.getId(), payment.getId(), BalanceBucket.AVAILABLE,
                payment.getTotalAmount(), SYSTEM_FAILURE_REASON));
        auditService.record(null, "RELEASE_PAYMENT_HOLD", "PAYMENT", payment.getId(),
                Map.of("heldAmount", payment.getTotalAmount()),
                Map.of("releasedAmount", payment.getTotalAmount(), "walletId", wallet.getId()),
                SYSTEM_FAILURE_REASON);

        Instant refundedAt = Instant.now();
        payment.setState(PaymentStatus.REFUNDED);
        PaymentTransition refundedTransition = transition(payment, PaymentStatus.FAILED,
                PaymentStatus.REFUNDED, "RECONCILIATION_RELEASED_HOLD",
                SYSTEM_FAILURE_REASON, refundedAt);
        payment.getTransitions().add(refundedTransition);
        entityManager.persist(refundedTransition);
        auditService.record(null, "RECONCILIATION_RESOLVE_PAYMENT", "PAYMENT", payment.getId(),
                Map.of("state", priorStatus.name()),
                Map.of("state", PaymentStatus.REFUNDED.name()), SYSTEM_FAILURE_REASON);
        return true;
    }

    private LedgerEntry ledgerEntry(Long walletId, Long paymentId, BalanceBucket bucket,
                                   BigDecimal amount, String reason) {
        return LedgerEntry.builder()
                .walletId(walletId)
                .paymentId(paymentId)
                .entryType(TransactionType.RELEASE)
                .balanceType(bucket)
                .amount(amount)
                .reason(reason)
                .build();
    }

    private PaymentTransition transition(Payment payment, PaymentStatus from, PaymentStatus to,
                                         String event, String reason, Instant transitionedAt) {
        return PaymentTransition.builder()
                .payment(payment)
                .fromState(from)
                .toState(to)
                .event(event)
                .reason(reason)
                .transitionedAt(transitionedAt)
                .build();
    }

    private boolean canResolveFailure(PaymentStatus status) {
        return status == PaymentStatus.UNKNOWN || status == PaymentStatus.SENT_TO_BILLER;
    }

    private boolean statusMatches(PaymentStatus internalStatus, String billerStatus) {
        return switch (internalStatus) {
            case COMPLETED -> "COMPLETED".equals(billerStatus);
            case FAILED, REFUNDED -> "FAILED".equals(billerStatus);
            default -> false;
        };
    }

    private boolean isSentOrFinal(PaymentStatus status) {
        return status == PaymentStatus.SENT_TO_BILLER
                || status == PaymentStatus.UNKNOWN
                || status == PaymentStatus.COMPLETED
                || status == PaymentStatus.FAILED
                || status == PaymentStatus.REFUNDED;
    }

    private ReconciliationItem createItem(
            ReconciliationReport report, Long paymentId, SettlementRecord record,
            String internalStatus, BigDecimal internalAmount, String discrepancyType) {
        return ReconciliationItem.builder()
                .report(report)
                .paymentId(paymentId)
                .paymentReference(record.paymentReference())
                .billerReference(record.billerReference())
                .internalStatus(internalStatus)
                .billerStatus(record.status())
                .internalAmount(internalAmount)
                .billerAmount(record.amount())
                .discrepancyType(discrepancyType)
                .billerRecord(record.rawRecord())
                .reviewStatus(ReviewStatus.OPEN)
                .build();
    }

    private ReconciliationItem createMissingItem(
            ReconciliationReport report, Payment payment, PaymentStatus originalState) {
        return ReconciliationItem.builder()
                .report(report)
                .paymentId(payment.getId())
                .paymentReference(payment.getReference())
                .billerReference(payment.getBillerReference())
                .internalStatus(originalState.name())
                .internalAmount(payment.getBillAmount())
                .discrepancyType(originalState == PaymentStatus.UNKNOWN
                        ? "UNKNOWN_MISSING_FROM_FILE" : "MISSING_FROM_FILE")
                .billerRecord(Map.of())
                .reviewStatus(ReviewStatus.OPEN)
                .build();
    }

    private ReconciliationViews.ReportView toReportView(ReconciliationReport report) {
        return new ReconciliationViews.ReportView(report.getId(), report.getSettlementFileId(),
                report.getBusinessDate(), report.getMatchedCount(), report.getMismatchCount(),
                report.getMissingCount(), report.getCreatedAt(),
                report.getItems().stream().map(this::toItemView).toList());
    }

    private ReconciliationViews.ItemView toItemView(ReconciliationItem item) {
        return new ReconciliationViews.ItemView(item.getId(), item.getPaymentId(),
                item.getPaymentReference(), item.getBillerReference(), item.getInternalStatus(),
                item.getBillerStatus(), item.getInternalAmount(), item.getBillerAmount(),
                item.getDiscrepancyType(), item.getBillerRecord(), item.getReviewStatus(),
                item.getReviewNote(), item.getReviewedBy(), item.getReviewedAt());
    }
}
