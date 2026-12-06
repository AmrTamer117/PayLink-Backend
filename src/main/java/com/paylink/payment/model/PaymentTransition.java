package com.paylink.payment.model;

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
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.Instant;

@Entity
@Immutable
@Table(name = "payment_transition", indexes = {
        @Index(name = "idx_transition_payment", columnList = "payment_id")
})
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class PaymentTransition {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(updatable = false, nullable = false)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "payment_id", updatable = false, nullable = false)
    private Payment payment;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_state", length = 25, updatable = false)
    private PaymentStatus fromState;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_state", length = 25, updatable = false, nullable = false)
    private PaymentStatus toState;

    @Column(name = "event", length = 64, updatable = false, nullable = false)
    private String event;

    @Column(name = "reason", length = 500, updatable = false)
    private String reason;

    @Column(name = "biller_response", columnDefinition = "text", updatable = false)
    private String billerResponse;

    @Column(name = "transitioned_at", updatable = false, nullable = false)
    private Instant transitionedAt;

    @PrePersist
    protected void onCreate() {
        if (this.transitionedAt == null) {
            this.transitionedAt = Instant.now();
        }
    }
}