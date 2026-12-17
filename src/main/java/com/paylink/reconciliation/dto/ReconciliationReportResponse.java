package com.paylink.reconciliation.dto;

import com.paylink.reconciliation.model.ReconciliationItem;
import com.paylink.reconciliation.model.ReconciliationReport;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record ReconciliationReportResponse(
        Long id,
        Long settlementFileId,
        LocalDate businessDate,
        int matchedCount,
        int mismatchCount,
        int missingCount,
        Instant createdAt,
        List<ReconciliationItemResponse> items
) {
    public static ReconciliationReportResponse from(ReconciliationReport report, List<ReconciliationItem> items) {
        List<ReconciliationItemResponse> itemResponses = (items != null)
                ? items.stream().map(ReconciliationItemResponse::from).toList()
                : List.of();
        return new ReconciliationReportResponse(
                report.getId(),
                report.getSettlementFileId(),
                report.getBusinessDate(),
                report.getMatchedCount(),
                report.getMismatchCount(),
                report.getMissingCount(),
                report.getCreatedAt(),
                itemResponses
        );
    }
}
