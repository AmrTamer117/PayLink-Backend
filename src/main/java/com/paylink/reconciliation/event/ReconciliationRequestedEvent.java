package com.paylink.reconciliation.event;

import com.paylink.integration.dto.SettlementRecord;

import java.time.LocalDate;
import java.util.List;

/**
 * Kafka event published to {@code paylink.reconciliation-events} after a valid
 * {@link com.paylink.reconciliation.model.SettlementFile} commits, carrying the persisted
 * file identifier and adapter-parsed settlement records for the reconciliation worker.
 */
public record ReconciliationRequestedEvent(
        Long settlementFileId,
        Long billerId,
        String billerCode,
        LocalDate businessDate,
        List<SettlementRecord> records
) {
    public ReconciliationRequestedEvent {
        records = (records != null) ? List.copyOf(records) : List.of();
    }
}
