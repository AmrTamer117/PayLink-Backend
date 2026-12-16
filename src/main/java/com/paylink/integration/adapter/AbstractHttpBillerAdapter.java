package com.paylink.integration.adapter;

import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.model.BillerResult;
import com.paylink.common.service.ConfigurationService;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;

abstract class AbstractHttpBillerAdapter implements BillerAdapter {

    protected static final int MONEY_SCALE = 2;
    private static final int DEFAULT_CONNECT_TIMEOUT_SECONDS = 5;

    protected final ConfigurationService configurationService;
    protected final String baseUrl;
    protected final HttpClient httpClient;

    protected AbstractHttpBillerAdapter(ConfigurationService configurationService, String baseUrl) {
        this.configurationService = configurationService;
        this.baseUrl = trimTrailingSlash(baseUrl);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(DEFAULT_CONNECT_TIMEOUT_SECONDS))
                .build();
    }

    protected Duration resolveTimeout() {
        int seconds = configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS);
        return Duration.ofSeconds(Math.max(seconds, 1));
    }

    protected String formatMoney(BigDecimal amount) {
        return amount.setScale(MONEY_SCALE, RoundingMode.HALF_UP).toPlainString();
    }

    protected BigDecimal parseMoney(String rawAmount) {
        return new BigDecimal(rawAmount).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    protected void validateCommonPaymentFields(BillerPaymentRequest request, String billerLabel) {
        if (request == null) {
            throw new InvalidRequestException(billerLabel + " payment request is required");
        }
        if (request.paymentReference() == null || request.paymentReference().isBlank()) {
            throw new InvalidRequestException("paymentReference is required for " + billerLabel + " payment");
        }
        if (request.amount() == null || request.amount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException("amount must be positive for " + billerLabel + " payment");
        }
    }

    protected BillerPaymentResponse timeoutResponse(String paymentReference, String billerLabel) {
        return new BillerPaymentResponse(
                billerCode(),
                paymentReference,
                null,
                BillerResult.TIMEOUT,
                billerLabel + " did not respond within the allowed timeout; payment status is unknown",
                "BILLER_TIMEOUT",
                null,
                Instant.now()
        );
    }

    protected Instant parseInstantOrNow(String raw) {
        if (raw == null || raw.isBlank()) {
            return Instant.now();
        }
        try {
            return Instant.parse(raw);
        } catch (RuntimeException ex) {
            return Instant.now();
        }
    }

    private String trimTrailingSlash(String url) {
        if (url != null && url.endsWith("/")) {
            return url.substring(0, url.length() - 1);
        }
        return url;
    }
}
