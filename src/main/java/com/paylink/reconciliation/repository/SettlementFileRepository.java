package com.paylink.reconciliation.repository;

import com.paylink.reconciliation.model.SettlementFile;
import com.paylink.reconciliation.model.SettlementFileStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface SettlementFileRepository extends JpaRepository<SettlementFile, Long> {

    Optional<SettlementFile> findByBillerIdAndBusinessDate(Long billerId, LocalDate businessDate);

    List<SettlementFile> findByBusinessDateOrderByCreatedAtDesc(LocalDate businessDate);

    List<SettlementFile> findByStatusOrderByCreatedAtDesc(SettlementFileStatus status);
}
