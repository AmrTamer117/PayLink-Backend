package com.paylink.reconciliation.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.kafka.KafkaTopics;
import com.paylink.common.model.BillerResult;
import com.paylink.common.service.AuditService;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Coordinates settlement file validation/ingestion (OQ-59) and Kafka-driven reconciliation
 * execution (FR-26, Hard Case #7) strictly through cross-module public service interfaces.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReconciliationService {

    public static final String DISCREPANCY_STATUS_MISMATCH = "STATUS_MISMATCH";
    public static final String DISCREPANCY_AMOUNT_MISMATCH = "AMOUNT_MISMATCH";
    public static final String DISCREPANCY_MISSING_IN_PAYLINK = "MISSING_IN_PAYLINK";

    private static final int MAX_FILE_TYPE_LENGTH = 20;
    private static final int MAX_FILE_NAME_LENGTH = 255;
    private static final int MAX_BILLER_REF_LENGTH = 100;
    private static final int MAX_ERROR_LENGTH = 2000;
    private static final int MAX_REVIEW_NOTE_LENGTH = 500;

    private final SettlementFileRepository settlementFileRepository;
    private final ReconciliationReportRepository reconciliationReportRepository;
    private final ReconciliationItemRepository reconciliationItemRepository;
    private final CatalogService catalogService;
    private final BillerGatewayService billerGatewayService;
    private final PaymentService paymentService;
    private final AuditService auditService;
    private final KafkaTemplate<String, ReconciliationRequestedEvent> kafkaTemplate;
    private final Clock clock;

    /**
     * Ingests raw settlement file content for a biller and business date using default file metadata.
     */
    @Transactional
    public SettlementFile submitSettlement(Long billerId, LocalDate businessDate, String rawContent) {
        return submitSettlement(billerId, businessDate, rawContent, null, null);
    }

    /**
     * Parses a biller settlement file strictly through {@link BillerGatewayService#parseSettlementFile}:
     * <ul>
     *   <li>Malformed or blank content (OQ-59): persists {@link SettlementFile} with
     *       {@link SettlementFileStatus#FAILED}, publishes no Kafka event, and makes zero payment
     *       or ledger mutations.</li>
     *   <li>Valid content: persists {@link SettlementFile} in the current transaction and publishes
     *       {@link ReconciliationRequestedEvent} to {@code paylink.reconciliation-events} only after
     *       commit.</li>
     * </ul>
     */
    @Transactional
    public SettlementFile submitSettlement(
            Long billerId,
            LocalDate businessDate,
            String rawContent,
            String fileName,
            String fileType
    ) {
        if (billerId == null) {
            throw new InvalidRequestException("billerId is required");
        }
        if (businessDate == null) {
            throw new InvalidRequestException("businessDate is required");
        }

        Biller biller = catalogService.getActiveBiller(billerId);
        String resolvedFileType = resolveFileType(fileType, biller.getCode());
        String resolvedFileName = resolveFileName(fileName, biller.getCode(), businessDate);
        String checksum = computeSha256Hex(rawContent);

        SettlementFile settlementFile = settlementFileRepository
                .findByBillerIdAndBusinessDate(biller.getId(), businessDate)
                .orElseGet(() -> SettlementFile.builder()
                        .billerId(biller.getId())
                        .businessDate(businessDate)
                        .build());

        settlementFile.setFileType(resolvedFileType);
        settlementFile.setFileName(resolvedFileName);
        settlementFile.setChecksum(checksum);

        List<SettlementRecord> parsedRecords;
        try {
            if (rawContent == null || rawContent.isBlank()) {
                throw new InvalidRequestException("Settlement file content must not be empty");
            }
            parsedRecords = billerGatewayService.parseSettlementFile(biller.getCode(), rawContent);
            if (parsedRecords == null) {
                parsedRecords = List.of();
            }
        } catch (RuntimeException ex) {
            String errorMessage = truncate(
                    (ex.getMessage() != null && !ex.getMessage().isBlank())
                            ? ex.getMessage()
                            : "Malformed settlement file",
                    MAX_ERROR_LENGTH
            );
            settlementFile.setStatus(SettlementFileStatus.FAILED);
            settlementFile.setRecordCount(0);
            settlementFile.setErrorMessage(errorMessage);
            settlementFile.setProcessedAt(clock.instant());
            SettlementFile failedFile = settlementFileRepository.save(settlementFile);

            auditService.record(
                    null,
                    "SETTLEMENT_FILE_FAILED",
                    "SETTLEMENT_FILE",
                    failedFile.getId(),
                    null,
                    Map.of(
                            "billerId", biller.getId(),
                            "businessDate", businessDate.toString(),
                            "status", SettlementFileStatus.FAILED.name()
                    ),
                    errorMessage
            );
            log.warn("Malformed settlement file rejected (OQ-59) for biller={} date={}: {}",
                    biller.getCode(), businessDate, errorMessage);
            return failedFile;
        }

        settlementFile.setStatus(SettlementFileStatus.PROCESSED);
        settlementFile.setRecordCount(parsedRecords.size());
        settlementFile.setErrorMessage(null);
        settlementFile.setProcessedAt(null);
        SettlementFile savedFile = settlementFileRepository.save(settlementFile);

        ReconciliationRequestedEvent event = new ReconciliationRequestedEvent(
                savedFile.getId(),
                biller.getId(),
                biller.getCode(),
                businessDate,
                parsedRecords
        );
        publishAfterCommit(event);
        return savedFile;
    }

    /**
     * Records a missing settlement file for a biller and business date with status
     * {@link SettlementFileStatus#MISSING}, publishing no Kafka event and making zero payment
     * or wallet mutations.
     */
    @Transactional
    public SettlementFile recordMissingSettlement(Long billerId, LocalDate businessDate, String reason) {
        if (billerId == null) {
            throw new InvalidRequestException("billerId is required");
        }
        if (businessDate == null) {
            throw new InvalidRequestException("businessDate is required");
        }

        Biller biller = catalogService.getActiveBiller(billerId);
        String resolvedFileType = resolveFileType(null, biller.getCode());
        String resolvedFileName = resolveFileName(null, biller.getCode(), businessDate);
        String errorMessage = truncate(
                (reason != null && !reason.isBlank())
                        ? reason.trim()
                        : "Settlement file missing for biller " + biller.getCode() + " on " + businessDate,
                MAX_ERROR_LENGTH
        );

        SettlementFile settlementFile = settlementFileRepository
                .findByBillerIdAndBusinessDate(biller.getId(), businessDate)
                .orElseGet(() -> SettlementFile.builder()
                        .billerId(biller.getId())
                        .businessDate(businessDate)
                        .build());

        settlementFile.setFileType(resolvedFileType);
        settlementFile.setFileName(resolvedFileName);
        settlementFile.setChecksum(null);
        settlementFile.setStatus(SettlementFileStatus.MISSING);
        settlementFile.setRecordCount(0);
        settlementFile.setErrorMessage(errorMessage);
        settlementFile.setProcessedAt(clock.instant());
        SettlementFile savedFile = settlementFileRepository.save(settlementFile);

        auditService.record(
                null,
                "SETTLEMENT_FILE_MISSING",
                "SETTLEMENT_FILE",
                savedFile.getId(),
                null,
                Map.of(
                        "billerId", biller.getId(),
                        "businessDate", businessDate.toString(),
                        "status", SettlementFileStatus.MISSING.name()
                ),
                errorMessage
        );
        log.warn("Missing settlement file recorded for biller={} date={}: {}",
                biller.getCode(), businessDate, errorMessage);
        return savedFile;
    }

    /**
     * Reconciles a persisted {@link SettlementFile} against PayLink payments for that biller and
     * business date strictly via {@link PaymentService} public methods.
     *
     * <p>Only the three specified outcomes are applied:
     * <ol>
     *   <li>{@code UNKNOWN} + present as paid -&gt; {@code UNKNOWN -> COMPLETED} (captures hold).</li>
     *   <li>{@code UNKNOWN} + absent from paid settlement -&gt; {@code UNKNOWN -> FAILED -> REFUNDED}
     *       (releases hold).</li>
     *   <li>{@code FAILED} or {@code REFUNDED} + listed as paid (Hard Case #7) -&gt; creates one
     *       {@code OPEN} {@code STATUS_MISMATCH} {@link ReconciliationItem} with zero payment or
     *       wallet mutations.</li>
     * </ol>
     * Idempotent on redelivery: non-{@code UNKNOWN} payments never re-trigger transitions and
     * already-flagged {@code STATUS_MISMATCH} items are not duplicated.
     */
    @Transactional
    public ReconciliationReport processReconciliation(ReconciliationRequestedEvent event) {
        if (event == null || event.settlementFileId() == null) {
            log.warn("Ignoring null reconciliation event or missing settlementFileId");
            return null;
        }

        SettlementFile settlementFile = settlementFileRepository.findById(event.settlementFileId()).orElse(null);
        if (settlementFile == null) {
            log.warn("SettlementFile id={} not found; skipping reconciliation event", event.settlementFileId());
            return null;
        }
        if (settlementFile.getStatus() == SettlementFileStatus.FAILED
                || settlementFile.getStatus() == SettlementFileStatus.MISSING) {
            log.warn("SettlementFile id={} is marked {}; skipping reconciliation",
                    settlementFile.getId(), settlementFile.getStatus());
            return null;
        }

        ReconciliationReport report = reconciliationReportRepository
                .findBySettlementFileId(settlementFile.getId())
                .orElseGet(() -> reconciliationReportRepository.save(ReconciliationReport.builder()
                        .settlementFileId(settlementFile.getId())
                        .businessDate(settlementFile.getBusinessDate())
                        .matchedCount(0)
                        .mismatchCount(0)
                        .missingCount(0)
                        .build()));

        Map<String, SettlementRecord> paidRecordsByRef = indexPaidRecords(event.records());
        List<PaymentResponse> payments = paymentService.findPaymentsForDate(
                settlementFile.getBillerId(), settlementFile.getBusinessDate()
        );

        int matchedCount = 0;
        int mismatchCount = 0;
        int missingCount = 0;
        Set<String> seenPaymentRefs = new HashSet<>();

        for (PaymentResponse payment : payments) {
            seenPaymentRefs.add(payment.reference());
            SettlementRecord paidRecord = paidRecordsByRef.get(payment.reference());
            PaymentStatus state = payment.state();

            if (state == PaymentStatus.UNKNOWN && paidRecord != null) {
                paymentService.resolveFromCallbackOrRecon(
                        payment.reference(),
                        BillerResult.SUCCESS,
                        "Confirmed paid in settlement file #" + settlementFile.getId(),
                        paidRecord.billerReference(),
                        null
                );
                matchedCount++;
            } else if (state == PaymentStatus.UNKNOWN) {
                paymentService.resolveFromCallbackOrRecon(
                        payment.reference(),
                        BillerResult.FAILED,
                        "Absent from settlement file #" + settlementFile.getId()
                                + "; resolved UNKNOWN to FAILED and REFUNDED",
                        null,
                        null
                );
                missingCount++;
            } else if ((state == PaymentStatus.FAILED || state == PaymentStatus.REFUNDED)
                    && paidRecord != null) {
                flagDiscrepancyIfAbsent(report, payment, paidRecord, DISCREPANCY_STATUS_MISMATCH);
                mismatchCount++;
            } else if (state == PaymentStatus.COMPLETED && paidRecord != null) {
                if (payment.billAmount() != null
                        && paidRecord.amount() != null
                        && payment.billAmount().compareTo(paidRecord.amount()) != 0) {
                    flagDiscrepancyIfAbsent(report, payment, paidRecord, DISCREPANCY_AMOUNT_MISMATCH);
                    mismatchCount++;
                } else {
                    matchedCount++;
                }
            }
        }

        for (Map.Entry<String, SettlementRecord> entry : paidRecordsByRef.entrySet()) {
            if (!seenPaymentRefs.contains(entry.getKey())) {
                flagMissingInPayLinkIfAbsent(report, entry.getValue());
                mismatchCount++;
            }
        }

        report.setMatchedCount(matchedCount);
        report.setMismatchCount(mismatchCount);
        report.setMissingCount(Math.max(report.getMissingCount(), missingCount));
        ReconciliationReport savedReport = reconciliationReportRepository.save(report);

        settlementFile.setStatus(SettlementFileStatus.PROCESSED);
        settlementFile.setProcessedAt(clock.instant());
        settlementFileRepository.save(settlementFile);

        auditService.record(
                null,
                "RECONCILIATION_COMPLETED",
                "RECONCILIATION_REPORT",
                savedReport.getId(),
                null,
                Map.of(
                        "settlementFileId", settlementFile.getId(),
                        "businessDate", settlementFile.getBusinessDate().toString(),
                        "matchedCount", savedReport.getMatchedCount(),
                        "mismatchCount", savedReport.getMismatchCount(),
                        "missingCount", savedReport.getMissingCount()
                ),
                "Daily biller reconciliation completed"
        );

        return savedReport;
    }

    /**
     * Lists all persisted reconciliation reports ordered newest-first with their discrepancy items.
     */
    @Transactional(readOnly = true)
    public List<ReconciliationReportResponse> listReports() {
        List<ReconciliationReport> reports = reconciliationReportRepository.findAll(
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))
        );
        return reports.stream()
                .map(report -> ReconciliationReportResponse.from(
                        report, reconciliationItemRepository.findByReportIdOrderByIdAsc(report.getId())
                ))
                .toList();
    }

    /**
     * Retrieves a single reconciliation report and its discrepancy items by report identifier.
     */
    @Transactional(readOnly = true)
    public ReconciliationReportResponse getReport(Long reportId) {
        ReconciliationReport report = reconciliationReportRepository.findById(reportId)
                .orElseThrow(() -> new ResourceNotFoundException("Reconciliation report not found: " + reportId));
        List<ReconciliationItem> items = reconciliationItemRepository.findByReportIdOrderByIdAsc(report.getId());
        return ReconciliationReportResponse.from(report, items);
    }

    /**
     * Marks an {@code OPEN} reconciliation discrepancy item as {@link ReviewStatus#REVIEWED},
     * persisting the authenticated reviewer, note, and timestamp and writing an audit log record
     * without changing any wallet balance, ledger row, or payment status (OQ-58, NFR-07).
     */
    @Transactional
    public ReconciliationItemResponse reviewItem(Long itemId, Long reviewerUserId, String reviewNote) {
        if (reviewerUserId == null) {
            throw new InvalidRequestException("Authenticated reviewer userId is required");
        }
        if (reviewNote == null || reviewNote.isBlank()) {
            throw new InvalidRequestException("reviewNote is required");
        }

        ReconciliationItem item = reconciliationItemRepository.findById(itemId)
                .orElseThrow(() -> new ResourceNotFoundException("Reconciliation item not found: " + itemId));

        ReviewStatus previousStatus = item.getReviewStatus();
        if (previousStatus == ReviewStatus.REVIEWED) {
            throw new BusinessConflictException(
                    "RECONCILIATION_ITEM_ALREADY_REVIEWED",
                    "Reconciliation item " + itemId + " has already been reviewed"
            );
        }

        String sanitizedNote = truncate(reviewNote.trim(), MAX_REVIEW_NOTE_LENGTH);
        item.setReviewStatus(ReviewStatus.REVIEWED);
        item.setReviewedBy(reviewerUserId);
        item.setReviewNote(sanitizedNote);
        item.setReviewedAt(clock.instant());
        ReconciliationItem saved = reconciliationItemRepository.save(item);

        auditService.record(
                reviewerUserId,
                "RECONCILIATION_ITEM_REVIEWED",
                "RECONCILIATION_ITEM",
                saved.getId(),
                Map.of("reviewStatus", previousStatus.name()),
                Map.of(
                        "reviewStatus", saved.getReviewStatus().name(),
                        "reviewedBy", reviewerUserId,
                        "reviewedAt", saved.getReviewedAt().toString(),
                        "paymentReference", saved.getPaymentReference(),
                        "discrepancyType", saved.getDiscrepancyType()
                ),
                sanitizedNote
        );

        return ReconciliationItemResponse.from(saved);
    }

    private void flagDiscrepancyIfAbsent(
            ReconciliationReport report,
            PaymentResponse payment,
            SettlementRecord paidRecord,
            String discrepancyType
    ) {
        boolean exists = reconciliationItemRepository.existsByReportIdAndPaymentReferenceAndDiscrepancyType(
                report.getId(), payment.reference(), discrepancyType
        );
        if (exists) {
            return;
        }
        ReconciliationItem item = ReconciliationItem.builder()
                .report(report)
                .paymentId(payment.paymentId())
                .paymentReference(payment.reference())
                .billerReference(truncate(paidRecord.billerReference(), MAX_BILLER_REF_LENGTH))
                .internalStatus(payment.state().name())
                .billerStatus(paidRecord.status().name())
                .internalAmount(payment.billAmount())
                .billerAmount(paidRecord.amount())
                .discrepancyType(discrepancyType)
                .billerRecord(toBillerRecordMap(paidRecord))
                .reviewStatus(ReviewStatus.OPEN)
                .build();
        reconciliationItemRepository.save(item);
    }

    private void flagMissingInPayLinkIfAbsent(ReconciliationReport report, SettlementRecord paidRecord) {
        String ref = paidRecord.paymentReference().trim();
        boolean exists = reconciliationItemRepository.existsByReportIdAndPaymentReferenceAndDiscrepancyType(
                report.getId(), ref, DISCREPANCY_MISSING_IN_PAYLINK
        );
        if (exists) {
            return;
        }
        ReconciliationItem item = ReconciliationItem.builder()
                .report(report)
                .paymentId(null)
                .paymentReference(ref)
                .billerReference(truncate(paidRecord.billerReference(), MAX_BILLER_REF_LENGTH))
                .internalStatus("NOT_FOUND")
                .billerStatus(paidRecord.status().name())
                .internalAmount(null)
                .billerAmount(paidRecord.amount())
                .discrepancyType(DISCREPANCY_MISSING_IN_PAYLINK)
                .billerRecord(toBillerRecordMap(paidRecord))
                .reviewStatus(ReviewStatus.OPEN)
                .build();
        reconciliationItemRepository.save(item);
    }

    private Map<String, SettlementRecord> indexPaidRecords(List<SettlementRecord> records) {
        Map<String, SettlementRecord> byRef = new LinkedHashMap<>();
        if (records == null) {
            return byRef;
        }
        for (SettlementRecord record : records) {
            if (record == null
                    || record.paymentReference() == null
                    || record.paymentReference().isBlank()
                    || record.status() != BillerResult.SUCCESS) {
                continue;
            }
            byRef.put(record.paymentReference().trim(), record);
        }
        return byRef;
    }

    private Map<String, Object> toBillerRecordMap(SettlementRecord record) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("billerCode", record.billerCode());
        map.put("paymentReference", record.paymentReference());
        map.put("billerReference", record.billerReference());
        map.put("amount", record.amount());
        map.put("currency", record.currency());
        map.put("status", record.status() != null ? record.status().name() : null);
        map.put("settledAt", record.settledAt() != null ? record.settledAt().toString() : null);
        return map;
    }

    private void publishAfterCommit(ReconciliationRequestedEvent event) {
        Runnable send = () -> sendToKafka(event);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }

    private void sendToKafka(ReconciliationRequestedEvent event) {
        String key = String.valueOf(event.settlementFileId());
        try {
            CompletableFuture<?> result = kafkaTemplate.send(KafkaTopics.RECONCILIATION_EVENTS, key, event);
            result.whenComplete((metadata, error) -> {
                if (error != null) {
                    log.error("Failed to publish reconciliation event settlementFileId={} to Kafka",
                            event.settlementFileId(), error);
                } else {
                    log.debug("Published reconciliation event settlementFileId={} to Kafka",
                            event.settlementFileId());
                }
            });
        } catch (RuntimeException ex) {
            log.error("Could not enqueue reconciliation event settlementFileId={} after commit",
                    event.settlementFileId(), ex);
        }
    }

    private String resolveFileType(String fileType, String billerCode) {
        if (fileType != null && !fileType.isBlank()) {
            return truncate(fileType.trim().toUpperCase(Locale.ROOT), MAX_FILE_TYPE_LENGTH);
        }
        if (billerCode != null) {
            return switch (billerCode.trim().toUpperCase(Locale.ROOT)) {
                case "ELECTROCO" -> "CSV";
                case "AQUACO" -> "XML";
                case "TOPUPNET" -> "JSON";
                default -> "SETTLEMENT";
            };
        }
        return "SETTLEMENT";
    }

    private String resolveFileName(String fileName, String billerCode, LocalDate businessDate) {
        if (fileName != null && !fileName.isBlank()) {
            return truncate(fileName.trim(), MAX_FILE_NAME_LENGTH);
        }
        String prefix = (billerCode != null && !billerCode.isBlank())
                ? billerCode.trim().toLowerCase(Locale.ROOT)
                : "biller";
        return truncate(prefix + "-settlement-" + businessDate, MAX_FILE_NAME_LENGTH);
    }

    private String computeSha256Hex(String content) {
        byte[] bytes = (content != null) ? content.getBytes(StandardCharsets.UTF_8) : new byte[0];
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
