package com.paylink.reconciliation.repository;

import com.paylink.reconciliation.model.ReconciliationReport;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ReconciliationReportRepository extends JpaRepository<ReconciliationReport, Long> {
    Optional<ReconciliationReport> findBySettlementFileId(Long settlementFileId);
}
