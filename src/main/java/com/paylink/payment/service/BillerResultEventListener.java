package com.paylink.payment.service;

import com.paylink.common.event.BillerResultReceived;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class BillerResultEventListener {

    private final PaymentService paymentService;

    @EventListener
    public void onBillerResultReceived(BillerResultReceived event) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
