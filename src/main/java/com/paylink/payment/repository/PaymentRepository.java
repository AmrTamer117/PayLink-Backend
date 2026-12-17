package com.paylink.payment.repository;

import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    Optional<Payment> findByReference(String reference);

    boolean existsByInquiryIdAndStateIn(Long inquiryId, Collection<PaymentStatus> states);

    @Query("SELECT p FROM Payment p WHERE p.customerId = :customerId "
            + "ORDER BY p.createdAt DESC, p.id DESC")
    Page<Payment> findByCustomerIdOrderByCreatedAtDesc(
            @Param("customerId") Long customerId,
            Pageable pageable
    );

    @Query("SELECT COALESCE(SUM(p.totalAmount), 0) FROM Payment p "
            + "WHERE p.customerId = :customerId "
            + "AND p.state IN :states "
            + "AND p.createdAt >= :from AND p.createdAt < :to")
    BigDecimal sumTotalAmountByCustomerIdAndStatesBetween(
            @Param("customerId") Long customerId,
            @Param("states") Collection<PaymentStatus> states,
            @Param("from") Instant from,
            @Param("to") Instant to
    );

    @Query("SELECT p FROM Payment p WHERE p.billerId = :billerId "
            + "AND p.createdAt >= :from AND p.createdAt < :to "
            + "ORDER BY p.createdAt ASC, p.id ASC")
    List<Payment> findByBillerIdAndCreatedAtRange(
            @Param("billerId") Long billerId,
            @Param("from") Instant from,
            @Param("to") Instant to
    );

    @Query("SELECT p FROM Payment p WHERE p.state = :state "
            + "AND p.unknownRetryCount < :maxRetries "
            + "AND (p.nextRetryAt IS NULL OR p.nextRetryAt <= :now) "
            + "ORDER BY p.createdAt ASC, p.id ASC")
    List<Payment> findDueUnknownPayments(
            @Param("state") PaymentStatus state,
            @Param("maxRetries") int maxRetries,
            @Param("now") Instant now
    );
}
