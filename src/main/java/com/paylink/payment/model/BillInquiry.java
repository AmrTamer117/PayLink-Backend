package com.paylink.payment.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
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
@Table(name = "bill_inquiry")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BillInquiry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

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

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @PrePersist
    protected void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public boolean isExpired(Instant now) {
        return now.isAfter(this.expiresAt);
    }
}