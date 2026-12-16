package com.paylink.payment.service;

import com.paylink.common.exception.InvalidStateTransitionException;
import com.paylink.common.service.AuditService;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.model.PaymentTransition;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.payment.repository.PaymentTransitionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class PaymentTransitionService {

    private static final String TRANSITION_ACTION = "PAYMENT_STATE_TRANSITION";
    private static final String REJECTION_ACTION = "PAYMENT_STATE_TRANSITION_REJECTED";
    private static final String PAYMENT_ENTITY = "PAYMENT";
    private static final int MAX_REASON_LENGTH = 500;

    private final PaymentRepository paymentRepository;
    private final PaymentTransitionRepository transitionRepository;
    private final AuditService auditService;

    @Transactional(noRollbackFor = InvalidStateTransitionException.class)
    public Payment transition(Payment payment, PaymentStatus targetState, String reason) {
        PaymentStatus currentState = payment.getState();
        if (!isAllowedTransition(currentState, targetState)) {
            reject(currentState, targetState, payment.getId());
        }

        payment.setState(targetState);
        Payment savedPayment = paymentRepository.save(payment);
        PaymentTransition transition = PaymentTransition.builder()
                .payment(savedPayment)
                .fromState(currentState)
                .toState(targetState)
                .event(TRANSITION_ACTION)
                .reason(limit(reason))
                .transitionedAt(Instant.now())
                .build();
        savedPayment.getTransitions().add(transition);
        transitionRepository.save(transition);
        auditService.record(null, TRANSITION_ACTION, PAYMENT_ENTITY, savedPayment.getId(),
                Map.of("state", currentState.name()),
                Map.of("state", targetState.name()), auditReason(reason));
        return savedPayment;
    }

    private boolean isAllowedTransition(PaymentStatus currentState, PaymentStatus targetState) {
        return switch (currentState) {
            case INITIATED -> targetState == PaymentStatus.FUNDS_HELD
                    || targetState == PaymentStatus.REJECTED;
            case FUNDS_HELD -> targetState == PaymentStatus.SENT_TO_BILLER;
            case SENT_TO_BILLER -> targetState == PaymentStatus.COMPLETED
                    || targetState == PaymentStatus.FAILED
                    || targetState == PaymentStatus.UNKNOWN;
            case UNKNOWN -> targetState == PaymentStatus.COMPLETED
                    || targetState == PaymentStatus.FAILED;
            case FAILED -> targetState == PaymentStatus.REFUNDED;
            case COMPLETED, REFUNDED, REJECTED -> false;
        };
    }

    private void reject(PaymentStatus currentState, PaymentStatus targetState, Long paymentId) {
        String message = "Cannot transition from " + currentState + " to " + targetState;
        auditService.record(null, REJECTION_ACTION, PAYMENT_ENTITY, paymentId,
                Map.of("state", currentState.name()),
                Map.of("requestedState", targetState.name()), message);
        throw new InvalidStateTransitionException(message);
    }

    private String limit(String reason) {
        if (reason == null || reason.length() <= MAX_REASON_LENGTH) {
            return reason;
        }
        return reason.substring(0, MAX_REASON_LENGTH);
    }

    private String auditReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "Payment state transition";
        }
        return limit(reason);
    }
}
