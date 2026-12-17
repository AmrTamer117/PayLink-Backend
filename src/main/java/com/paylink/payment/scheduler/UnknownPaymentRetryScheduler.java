package com.paylink.payment.scheduler;

import com.paylink.biller.service.CatalogService;
import com.paylink.common.service.ConfigurationService;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.payment.command.PaymentCommand;
import com.paylink.payment.command.RetryUnknownPaymentCommand;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.payment.service.PaymentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Scheduled invoker for {@link RetryUnknownPaymentCommand} (Pattern #6 — Command).
 * Polls for due {@code UNKNOWN} payments whose retry count is below the configured
 * {@code UNKNOWN_RETRY_MINUTES} schedule length and delegates each payment to a command object.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UnknownPaymentRetryScheduler {

    private final PaymentRepository paymentRepository;
    private final PaymentService paymentService;
    private final CatalogService catalogService;
    private final BillerGatewayService billerGatewayService;
    private final ConfigurationService configurationService;
    private final Clock clock;

    /**
     * Loads due {@code UNKNOWN} payments and executes one {@link PaymentCommand} per payment.
     * Exposed as a public method so tests can drive retry ticks directly with a controllable {@link Clock}.
     */
    @Scheduled(fixedDelayString = "${paylink.payment.unknown-retry-poll-ms:15000}")
    public void retryDueUnknownPayments() {
        List<Integer> retryOffsets = configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES);
        if (retryOffsets == null || retryOffsets.isEmpty()) {
            log.warn("Configuration key {} is empty; skipping UNKNOWN payment retry tick",
                    ConfigurationService.UNKNOWN_RETRY_MINUTES);
            return;
        }

        int maxRetries = retryOffsets.size();
        Instant now = clock.instant();
        List<Payment> duePayments = paymentRepository.findDueUnknownPayments(
                PaymentStatus.UNKNOWN, maxRetries, now
        );
        if (duePayments.isEmpty()) {
            return;
        }

        for (Payment payment : duePayments) {
            PaymentCommand command = createRetryCommand(payment.getReference());
            try {
                command.execute();
            } catch (RuntimeException ex) {
                log.error("Failed executing RetryUnknownPaymentCommand for payment ref={}: {}",
                        payment.getReference(), ex.getMessage(), ex);
            }
        }
    }

    protected PaymentCommand createRetryCommand(String paymentReference) {
        return new RetryUnknownPaymentCommand(
                paymentReference,
                paymentRepository,
                paymentService,
                catalogService,
                billerGatewayService,
                configurationService
        );
    }
}
