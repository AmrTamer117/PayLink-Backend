package com.paylink.integration.adapter;

import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.model.BillerResult;
import com.paylink.common.service.ConfigurationService;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.dto.SettlementRecord;
import com.paylink.integration.util.SensitiveDataMasker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Slf4j
@Component
public class TopUpNetAdapter implements BillerAdapter {

    public static final String BILLER_CODE = "TOPUPNET";
    private static final int MONEY_SCALE = 2;
    private static final Pattern EGYPTIAN_MOBILE_PATTERN = Pattern.compile("^01[0125][0-9]{8}$");

    private final ConfigurationService configurationService;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final HttpClient httpClient;

    public TopUpNetAdapter(
            ConfigurationService configurationService,
            ObjectMapper objectMapper,
            @Value("${paylink.billers.topupnet.base-url:http://localhost:8083}") String baseUrl
    ) {
        this.configurationService = configurationService;
        this.objectMapper = objectMapper;
        this.baseUrl = trimTrailingSlash(baseUrl);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public String billerCode() {
        return BILLER_CODE;
    }

    @Override
    public BillerInquiryResponse inquire(BillerInquiryRequest request) {
        if (request == null) {
            throw new InvalidRequestException("TopUpNet inquiry request is required");
        }
        String mobileNumber = request.getInput("mobileNumber", "mobile_number");
        if (mobileNumber == null || !EGYPTIAN_MOBILE_PATTERN.matcher(mobileNumber).matches()) {
            throw new InvalidRequestException(
                    "mobileNumber must be a valid Egyptian mobile number matching ^01[0125][0-9]{8}$"
            );
        }
        return new BillerInquiryResponse(
                BILLER_CODE,
                mobileNumber,
                null,
                null,
                "EGP",
                null,
                "AVAILABLE",
                null
        );
    }

    @Override
    public BillerPaymentResponse pay(BillerPaymentRequest request) {
        if (request == null) {
            throw new InvalidRequestException("TopUpNet payment request is required");
        }
        String mobileNumber = request.getInput("mobileNumber", "mobile_number");
        if (mobileNumber == null) {
            throw new InvalidRequestException("mobileNumber is required for TopUpNet top-up");
        }
        if (request.paymentReference() == null || request.paymentReference().isBlank()) {
            throw new InvalidRequestException("paymentReference is required for TopUpNet top-up");
        }
        if (request.amount() == null || request.amount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException("amount must be positive for TopUpNet top-up");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reference", request.paymentReference());
        payload.put("mobileNumber", mobileNumber);
        payload.put("amount", request.amount().setScale(MONEY_SCALE, RoundingMode.HALF_UP).toPlainString());

        String jsonBody = objectMapper.writeValueAsString(payload);
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/topups"))
                .timeout(resolveTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();

        try {
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            String body = response.body() != null ? response.body() : "";
            String sanitized = SensitiveDataMasker.mask(body);
            JsonNode root = tryParseJson(body);

            // FR-14 / FR-15: TopUpNet is strictly async — initial acceptance NEVER marks Completed (SUCCESS).
            if (response.statusCode() == 202
                    || (response.statusCode() == 200 && root != null
                    && "accepted".equalsIgnoreCase(root.path("status").asString("")))) {
                return new BillerPaymentResponse(
                        BILLER_CODE,
                        request.paymentReference(),
                        null,
                        BillerResult.ACCEPTED,
                        null,
                        null,
                        sanitized,
                        Instant.now()
                );
            }

            String errorCode = root != null ? root.path("error").asString("HTTP_" + response.statusCode())
                    : "HTTP_" + response.statusCode();
            return new BillerPaymentResponse(
                    BILLER_CODE,
                    request.paymentReference(),
                    null,
                    BillerResult.FAILED,
                    normalizeErrorReason(errorCode),
                    errorCode,
                    sanitized,
                    Instant.now()
            );
        } catch (HttpTimeoutException ex) {
            log.warn("TopUpNet request timed out for ref={}", request.paymentReference());
            return timeoutResponse(request.paymentReference());
        } catch (IOException ex) {
            log.warn("TopUpNet network error for ref={}: {}", request.paymentReference(), ex.getMessage());
            return timeoutResponse(request.paymentReference());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return timeoutResponse(request.paymentReference());
        }
    }

    @Override
    public BillerPaymentResponse queryStatus(String paymentReference) {
        if (paymentReference == null || paymentReference.isBlank()) {
            throw new InvalidRequestException("paymentReference is required");
        }
        return new BillerPaymentResponse(
                BILLER_CODE,
                paymentReference,
                null,
                BillerResult.ACCEPTED,
                null,
                "AWAITING_ASYNC_CALLBACK",
                null,
                Instant.now()
        );
    }

    @Override
    public List<SettlementRecord> parseSettlementFile(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            return List.of();
        }
        JsonNode root = objectMapper.readTree(rawContent);
        JsonNode transactions = root.path("transactions");
        if (!transactions.isArray()) {
            return List.of();
        }
        List<SettlementRecord> records = new ArrayList<>();
        for (JsonNode tx : transactions) {
            String ref = tx.path("reference").asString("");
            String billerRef = tx.path("billerReference").asString("");
            BigDecimal amount = new BigDecimal(tx.path("amount").asString("0.00"))
                    .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            String currency = tx.path("currency").asString("EGP");
            String statusRaw = tx.path("status").asString("");
            BillerResult status = "success".equalsIgnoreCase(statusRaw)
                    ? BillerResult.SUCCESS
                    : BillerResult.FAILED;
            String ts = tx.hasNonNull("callbackTimestamp")
                    ? tx.path("callbackTimestamp").asString("")
                    : tx.path("acceptedAt").asString("");
            Instant settledAt = parseInstantOrNow(ts);

            records.add(new SettlementRecord(
                    BILLER_CODE, ref, billerRef, amount, currency, status, settledAt
            ));
        }
        return List.copyOf(records);
    }

    private String normalizeErrorReason(String errorCode) {
        return switch (errorCode) {
            case "INVALID_REQUEST" -> "Invalid mobile top-up request details submitted";
            case "SERVICE_UNAVAILABLE" -> "TopUpNet service is temporarily unavailable. Please try again later.";
            default -> "TopUpNet rejected the mobile top-up request";
        };
    }

    private BillerPaymentResponse timeoutResponse(String paymentReference) {
        return new BillerPaymentResponse(
                BILLER_CODE,
                paymentReference,
                null,
                BillerResult.TIMEOUT,
                "TopUpNet did not respond within the allowed timeout; payment status is unknown",
                "BILLER_TIMEOUT",
                null,
                Instant.now()
        );
    }

    private Duration resolveTimeout() {
        int seconds = configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS);
        return Duration.ofSeconds(Math.max(seconds, 1));
    }

    private JsonNode tryParseJson(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(body);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private Instant parseInstantOrNow(String raw) {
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
