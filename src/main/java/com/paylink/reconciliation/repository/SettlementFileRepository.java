package com.paylink.reconciliation.repository;

import com.paylink.reconciliation.model.SettlementFile;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Optional;

public interface SettlementFileRepository extends JpaRepository<SettlementFile, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select file from SettlementFile file
            where file.billerId = :billerId and file.businessDate = :businessDate
            """)
    Optional<SettlementFile> findByBillerAndDateForUpdate(
            @Param("billerId") Long billerId,
            @Param("businessDate") LocalDate businessDate);

    boolean existsByBillerIdAndBusinessDate(Long billerId, LocalDate businessDate);
}
