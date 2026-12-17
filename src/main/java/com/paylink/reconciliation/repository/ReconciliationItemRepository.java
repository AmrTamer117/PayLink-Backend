package com.paylink.reconciliation.repository;

import com.paylink.reconciliation.model.ReconciliationItem;
import com.paylink.reconciliation.model.ReviewStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ReconciliationItemRepository extends JpaRepository<ReconciliationItem, Long> {

    List<ReconciliationItem> findByReportIdOrderByIdAsc(Long reportId);

    List<ReconciliationItem> findByReportIdAndReviewStatusOrderByIdAsc(Long reportId, ReviewStatus reviewStatus);

    List<ReconciliationItem> findByReviewStatusOrderByIdDesc(ReviewStatus reviewStatus);

    boolean existsByReportIdAndPaymentReferenceAndDiscrepancyType(
            Long reportId,
            String paymentReference,
            String discrepancyType
    );
}
