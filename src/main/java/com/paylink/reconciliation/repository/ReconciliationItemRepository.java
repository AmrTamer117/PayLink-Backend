package com.paylink.reconciliation.repository;

import com.paylink.reconciliation.model.ReconciliationItem;
import com.paylink.reconciliation.model.ReviewStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ReconciliationItemRepository extends JpaRepository<ReconciliationItem, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select item from ReconciliationItem item where item.id = :itemId")
    Optional<ReconciliationItem> findByIdForUpdate(@Param("itemId") Long itemId);

    long countByReportIdAndReviewStatus(Long reportId, ReviewStatus reviewStatus);
}
