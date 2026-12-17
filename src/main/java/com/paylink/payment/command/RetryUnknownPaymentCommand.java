package com.paylink.payment.command;

import com.paylink.biller.model.Biller;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.model.BillerResult;
import com.paylink.common.service.ConfigurationService;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.payment.service.PaymentService;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Concrete {@link PaymentCommand} (Pattern #6) that queries a biller for a single {@code UNKNOWN}
 * payment and delegates state transitions, wallet capture/release, and notification publishing to
 * {@link PaymentService}'s locked/transactional hooks:
 * <ul>
 *   <li>Confirmed ({@link BillerResult#SUCCESS}) -&gt; {@code UNKNOWN -> COMPLETED} + single capture + event.</li>
 *   <li>Refused (definitive {@link BillerResult#FAILED}) -&gt; {@code UNKNOWN -> FAILED -> REFUNDED}
 *       + single release + event.</li>
 *   <li>Inconclusive ({@link BillerResult#TIMEOUT}, {@link BillerResult#ACCEPTED}, transient 5xx outage,
 *       or exception) -&gt; stays {@code UNKNOWN}, increments retry count, schedules next absolute offset,
 *       and never auto-refunds when retries are exhausted.</li>
 * </ul>
 */
@Slf4j
public class RetryUnknownPaymentCommand implements PaymentCommand {

    private static final Set<String> TRANSIENT_OUTAGE_ERROR_CODES = Set.of(
            "SERVICE_UNAVAILABLE",
            "BILLER_TIMEOUT",
            "BILLER_EMPTY_RESPONSE",
            "BILLER_INTEGRATION_ERROR",
            "AQ_ERR_INTERNAL",
            "HTTP_500",
            "HTTP_502",
            "HTTP_503",
            "HTTP_504"
    );

    private final String paymentReference;
    private final PaymentRepository paymentRepository;
    private final PaymentService paymentService;
    private final CatalogService catalogService;
    private final BillerGatewayService billerGatewayService;
    private final ConfigurationService configurationService;

    public RetryUnknownPaymentCommand(
            String paymentReference,
            PaymentRepository paymentRepository,
            PaymentService paymentService,
            CatalogService catalogService,
            BillerGatewayService billerGatewayService,
            ConfigurationService configurationService
    ) {
        this.paymentReference = Objects.requireNonNull(paymentReference, "paymentReference is required");
        this.paymentRepository = Objects.requireNonNull(paymentRepository, "paymentRepository is required");
        this.paymentService = Objects.requireNonNull(paymentService, "paymentService is required");
        this.catalogService = Objects.requireNonNull(catalogService, "catalogService is required");
        this.billerGatewayService = Objects.requireNonNull(billerGatewayService, "billerGatewayService is required");
        this.configurationService = Objects.requireNonNull(configurationService, "configurationService is required");
    }

    @Override
    public void execute() {
        Payment payment = paymentRepository.findByReference(paymentReference).orElse(null);
        if (payment == null) {
            log.warn("RetryUnknownPaymentCommand skipped: payment not found for ref={}", paymentReference);
            return;
        }
        if (payment.getState() != PaymentStatus.UNKNOWN) {
            log.debug("RetryUnknownPaymentCommand skipped: payment ref={} is in state={}",
                    paymentReference, payment.getState());
            return;
        }

        List<Integer> retryOffsets = configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES);
        if (retryOffsets == null || retryOffsets.isEmpty()) {
            log.warn("Configuration key {} is empty; skipping retry for payment ref={}",
                    ConfigurationService.UNKNOWN_RETRY_MINUTES, paymentReference);
            return;
        }

        int maxRetries = retryOffsets.size();
        if (payment.getUnknownRetryCount() >= maxRetries) {
            log.debug("Retry budget exhausted ({}/{}) for UNKNOWN payment ref={}; leaving for nightly reconciliation",
                    payment.getUnknownRetryCount(), maxRetries, paymentReference);
            return;
        }

        Biller biller = catalogService.findBillerById(payment.getBillerId()).orElse(null);
        if (biller == null || biller.getCode() == null || biller.getCode().isBlank()) {
            log.error("Cannot query biller for UNKNOWN payment ref={}: billerId={} not found",
                    paymentReference, payment.getBillerId());
            paymentService.recordInconclusiveUnknownRetry(paymentReference, retryOffsets, null);
            return;
        }

        BillerPaymentResponse response = queryBillerSafely(biller.getCode(), payment.getReference());
        int attemptNumber = payment.getUnknownRetryCount() + 1;

        if (response != null && response.result() == BillerResult.SUCCESS) {
            paymentService.resolveFromCallbackOrRecon(
                    payment.getReference(),
                    BillerResult.SUCCESS,
                    "Payment confirmed by " + biller.getCode() + " on UNKNOWN retry #" + attemptNumber,
                    response.billerReference(),
                    response.sanitizedRawResponse()
            );
            return;
        }

        if (isDefinitiveRefusal(response)) {
            String failReason = (response.failureReason() != null && !response.failureReason().isBlank())
                    ? response.failureReason()
                    : "Payment refused by " + biller.getCode() + " on UNKNOWN retry #" + attemptNumber;
            paymentService.resolveFromCallbackOrRecon(
                    payment.getReference(),
                    BillerResult.FAILED,
                    failReason,
                    response.billerReference(),
                    response.sanitizedRawResponse()
            );
            return;
        }

        String rawResponse = (response != null) ? response.sanitizedRawResponse() : null;
        paymentService.recordInconclusiveUnknownRetry(payment.getReference(), retryOffsets, rawResponse);
    }

    private BillerPaymentResponse queryBillerSafely(String billerCode, String reference) {
        try {
            return billerGatewayService.queryStatus(billerCode, reference);
        } catch (RuntimeException ex) {
            log.warn("Biller status query failed for UNKNOWN payment ref={} biller={}: {}",
                    reference, billerCode, ex.getMessage());
            return null;
        }
    }

    private boolean isDefinitiveRefusal(BillerPaymentResponse response) {
        if (response == null || response.result() != BillerResult.FAILED) {
            return false;
        }
        String errorCode = response.errorCode();
        if (errorCode == null || errorCode.isBlank()) {
            return true;
        }
        String normalized = errorCode.trim().toUpperCase(Locale.ROOT);
        return !TRANSIENT_OUTAGE_ERROR_CODES.contains(normalized);
    }
}
