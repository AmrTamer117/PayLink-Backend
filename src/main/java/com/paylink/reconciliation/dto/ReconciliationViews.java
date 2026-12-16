package com.paylink.reconciliation.dto;

import com.paylink.reconciliation.model.ReviewStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public final class ReconciliationViews {

    private ReconciliationViews() {
    }

    public record ReportView(
            Long id,
            Long settlementFileId,
            LocalDate businessDate,
            int matchedCount,
            int mismatchCount,
            int missingCount,
            Instant createdAt,
            List<ItemView> items) {
    }

    public record ItemView(
            Long id,
            Long paymentId,
            String paymentReference,
            String billerReference,
            String internalStatus,
            String billerStatus,
            BigDecimal internalAmount,
            BigDecimal billerAmount,
            String discrepancyType,
            Map<String, Object> billerRecord,
            ReviewStatus reviewStatus,
            String reviewNote,
            Long reviewedBy,
            Instant reviewedAt) {
    }

    public record QueuedFileView(
            Long id,
            Long billerId,
            LocalDate businessDate,
            String fileName,
            String status) {
    }

    public record SettlementFileView(
            Long id,
            Long billerId,
            LocalDate businessDate,
            String fileName,
            String status,
            String errorMessage,
            Long reportId,
            Instant processedAt) {
    }
}
