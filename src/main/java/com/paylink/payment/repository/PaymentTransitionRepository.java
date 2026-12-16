package com.paylink.payment.repository;

import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentTransition;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PaymentTransitionRepository extends JpaRepository<PaymentTransition, Long> {

    List<PaymentTransition> findByPaymentOrderByTransitionedAtAsc(Payment payment);
}
