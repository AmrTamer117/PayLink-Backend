package com.paylink.reconciliation.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

@Entity
@Table(name = "reconciliation_item", indexes = {
        @Index(name = "idx_recon_item_report_review", columnList = "report_id, review_status"),
        @Index(name = "idx_recon_item_payment_ref", columnList = "payment_reference")
})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReconciliationItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "report_id", nullable = false)
    private ReconciliationReport report;

    @Column(name = "payment_id")
    private Long paymentId;

    @Column(name = "reviewed_by")
    private Long reviewedBy;

    @Column(name = "payment_reference", length = 64, nullable = false)
    private String paymentReference;

    @Column(name = "biller_reference", length = 100)
    private String billerReference;

    @Column(name = "internal_status", length = 30)
    private String internalStatus;

    @Column(name = "biller_status", length = 30)
    private String billerStatus;

    @Column(name = "internal_amount", precision = 19, scale = 2)
    private BigDecimal internalAmount;

    @Column(name = "biller_amount", precision = 19, scale = 2)
    private BigDecimal billerAmount;

    @Column(name = "discrepancy_type", length = 50, nullable = false)
    private String discrepancyType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "biller_record", columnDefinition = "jsonb")
    private Map<String, Object> billerRecord;

    @Enumerated(EnumType.STRING)
    @Column(name = "review_status", length = 20, nullable = false)
    @Builder.Default
    private ReviewStatus reviewStatus = ReviewStatus.OPEN;

    @Column(name = "review_note", length = 500)
    private String reviewNote;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;
}