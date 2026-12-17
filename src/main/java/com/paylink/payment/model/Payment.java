package com.paylink.payment.model;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Entity
@Table(name = "payment", uniqueConstraints = {
        @UniqueConstraint(name = "uk_payment_reference", columnNames = "reference")
}, indexes = {
        @Index(name = "idx_payment_customer_created", columnList = "customer_id, created_at"),
        @Index(name = "idx_payment_state_retry", columnList = "state, next_retry_at"),
        @Index(name = "idx_payment_biller_date", columnList = "biller_id, created_at")
})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "reference", length = 64, nullable = false)
    private String reference;

    @Column(name = "inquiry_id")
    private Long inquiryId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "agent_id")
    private Long agentId;

    @Column(name = "funding_wallet_id", nullable = false)
    private Long fundingWalletId;

    @Column(name = "biller_id", nullable = false)
    private Long billerId;

    @Column(name = "service_id", nullable = false)
    private Long serviceId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "input_values", columnDefinition = "jsonb", nullable = false)
    private Map<String, Object> inputValues;

    @Column(name = "bill_amount", precision = 19, scale = 2, nullable = false)
    private BigDecimal billAmount;

    @Column(name = "service_fee", precision = 19, scale = 2, nullable = false)
    private BigDecimal serviceFee;

    @Column(name = "total_amount", precision = 19, scale = 2, nullable = false)
    private BigDecimal totalAmount;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", length = 25, nullable = false)
    @Builder.Default
    private PaymentStatus state = PaymentStatus.INITIATED;

    @Column(name = "failure_reason", length = 500)
    private String failureReason;

    @Column(name = "biller_reference", length = 100)
    private String billerReference;

    @Column(name = "last_biller_response", columnDefinition = "text")
    private String lastBillerResponse;

    @Column(name = "unknown_retry_count", nullable = false)
    @Builder.Default
    private int unknownRetryCount = 0;

    @Column(name = "unknown_since")
    private Instant unknownSince;

    @Column(name = "next_retry_at")
    private Instant nextRetryAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @OneToMany(mappedBy = "payment", cascade = CascadeType.PERSIST)
    @OrderBy("transitionedAt ASC")
    @Builder.Default
    private List<PaymentTransition> transitions = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        this.updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }
}