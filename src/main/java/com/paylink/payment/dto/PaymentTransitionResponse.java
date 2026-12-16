package com.paylink.payment.dto;

import com.paylink.integration.util.SensitiveDataMasker;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.model.PaymentTransition;

import java.time.Instant;

public record PaymentTransitionResponse(
        Long transitionId,
        PaymentStatus fromState,
        PaymentStatus toState,
        String event,
        String reason,
        String billerResponse,
        Instant transitionedAt
) {
    public static PaymentTransitionResponse from(PaymentTransition transition) {
        return new PaymentTransitionResponse(
                transition.getId(),
                transition.getFromState(),
                transition.getToState(),
                transition.getEvent(),
                transition.getReason(),
                SensitiveDataMasker.mask(transition.getBillerResponse()),
                transition.getTransitionedAt()
        );
    }
}
