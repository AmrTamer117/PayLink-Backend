package com.paylink.reconciliation.dto;

import com.paylink.reconciliation.model.SettlementFile;
import com.paylink.reconciliation.model.SettlementFileStatus;

import java.time.Instant;
import java.time.LocalDate;

public record SettlementFileResponse(
        Long settlementFileId,
        Long billerId,
        String fileType,
        LocalDate businessDate,
        String fileName,
        String checksum,
        SettlementFileStatus status,
        Integer recordCount,
        String errorMessage,
        Instant createdAt,
        Instant processedAt
) {
    public static SettlementFileResponse from(SettlementFile file) {
        return new SettlementFileResponse(
                file.getId(),
                file.getBillerId(),
                file.getFileType(),
                file.getBusinessDate(),
                file.getFileName(),
                file.getChecksum(),
                file.getStatus(),
                file.getRecordCount(),
                file.getErrorMessage(),
                file.getCreatedAt(),
                file.getProcessedAt()
        );
    }
}
