package com.paylink.wallet.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Immutable
@Table(name = "ledger_entry", indexes = {
        @Index(name = "idx_ledger_wallet_bucket", columnList = "wallet_id, balance_type"),
        @Index(name = "idx_ledger_payment", columnList = "payment_id"),
        @Index(name = "idx_ledger_created_at", columnList = "created_at")
})
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class LedgerEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(updatable = false, nullable = false)
    private Long id;

    @Column(name = "wallet_id", updatable = false, nullable = false)
    private Long walletId;

    @Column(name = "payment_id", updatable = false)
    private Long paymentId;

    @Column(name = "refund_request_id", updatable = false)
    private Long refundRequestId;

    @Column(name = "performed_by_user_id", updatable = false)
    private Long performedByUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", length = 25, updatable = false, nullable = false)
    private TransactionType entryType;

    @Enumerated(EnumType.STRING)
    @Column(name = "balance_type", length = 20, updatable = false, nullable = false)
    private BalanceBucket balanceType;

    @Enumerated(EnumType.STRING)
    @Column(name = "topup_method", length = 20, updatable = false)
    private TopUpMethod topupMethod;

    @Column(name = "amount", precision = 19, scale = 2, updatable = false, nullable = false)
    private BigDecimal amount;

    @Column(name = "reason", length = 255, updatable = false, nullable = false)
    private String reason;

    @Column(name = "created_at", updatable = false, nullable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }
}