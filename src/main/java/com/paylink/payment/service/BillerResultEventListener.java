package com.paylink.payment.service;

import com.paylink.common.event.BillerResultReceived;
import com.paylink.common.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Listens for normalized {@link BillerResultReceived} domain events emitted by the Integration
 * module (e.g., signed TopUpNet webhooks) and delegates resolution to
 * {@link PaymentService#resolveFromCallbackOrRecon}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BillerResultEventListener {

    private final PaymentService paymentService;

    @EventListener
    public void onBillerResultReceived(BillerResultReceived event) {
        if (event == null || event.paymentReference() == null) {
            return;
        }
        try {
            paymentService.resolveFromCallbackOrRecon(
                    event.paymentReference(),
                    event.result(),
                    event.failureReason(),
                    event.billerReference(),
                    event.sanitizedRawResponse()
            );
        } catch (ResourceNotFoundException ex) {
            log.warn("Received BillerResultReceived for unknown payment reference={}: {}",
                    event.paymentReference(), ex.getMessage());
        }
    }
}
