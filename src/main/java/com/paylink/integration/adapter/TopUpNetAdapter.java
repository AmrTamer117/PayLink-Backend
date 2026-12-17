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
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Slf4j
@Component
public class TopUpNetAdapter extends AbstractHttpBillerAdapter {

    public static final String BILLER_CODE = "TOPUPNET";
    private static final String BILLER_LABEL = "TopUpNet";
    private static final Pattern EGYPTIAN_MOBILE_PATTERN = Pattern.compile("^01[0125][0-9]{8}$");

    private final ObjectMapper objectMapper;

    public TopUpNetAdapter(
            ConfigurationService configurationService,
            ObjectMapper objectMapper,
            @Value("${paylink.billers.topupnet.base-url:http://localhost:8083}") String baseUrl
    ) {
        super(configurationService, baseUrl);
        this.objectMapper = objectMapper;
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
        validateCommonPaymentFields(request, BILLER_LABEL);
        String mobileNumber = request.getInput("mobileNumber", "mobile_number");
        if (mobileNumber == null) {
            throw new InvalidRequestException("mobileNumber is required for TopUpNet top-up");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reference", request.paymentReference());
        payload.put("mobileNumber", mobileNumber);
        payload.put("amount", formatMoney(request.amount()));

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
                        BILLER_CODE, request.paymentReference(), null, BillerResult.ACCEPTED,
                        null, null, sanitized, Instant.now()
                );
            }

            String errorCode = root != null ? root.path("error").asString("HTTP_" + response.statusCode())
                    : "HTTP_" + response.statusCode();
            return new BillerPaymentResponse(
                    BILLER_CODE, request.paymentReference(), null, BillerResult.FAILED,
                    normalizeErrorReason(errorCode), errorCode, sanitized, Instant.now()
            );
        } catch (HttpTimeoutException ex) {
            log.warn("TopUpNet request timed out for ref={}", request.paymentReference());
            return timeoutResponse(request.paymentReference(), BILLER_LABEL);
        } catch (IOException ex) {
            log.warn("TopUpNet network error for ref={}: {}",
                    request.paymentReference(), SensitiveDataMasker.mask(ex.getMessage()));
            return timeoutResponse(request.paymentReference(), BILLER_LABEL);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return timeoutResponse(request.paymentReference(), BILLER_LABEL);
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
        JsonNode root = tryParseJson(rawContent);
        if (root == null || !root.isObject()) {
            throw new InvalidRequestException("Invalid TopUpNet JSON settlement file");
        }
        JsonNode transactions = root.get("transactions");
        if (transactions == null || !transactions.isArray()) {
            throw new InvalidRequestException("Invalid TopUpNet JSON settlement file: missing transactions array");
        }
        List<SettlementRecord> records = new ArrayList<>();
        for (JsonNode tx : transactions) {
            String reference = tx.path("reference").asString("").trim();
            if (reference.isBlank()) {
                throw new InvalidRequestException("Missing reference in TopUpNet JSON settlement record");
            }
            String rawAmount = tx.path("amount").asString("").trim();
            if (rawAmount.isBlank()) {
                throw new InvalidRequestException("Missing amount in TopUpNet JSON settlement record");
            }
            BigDecimal amount;
            try {
                amount = parseMoney(rawAmount);
            } catch (NumberFormatException ex) {
                throw new InvalidRequestException("Invalid amount in TopUpNet JSON settlement record: " + rawAmount);
            }
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                throw new InvalidRequestException("Settlement amount must be positive: " + rawAmount);
            }
            BillerResult status = "success".equalsIgnoreCase(tx.path("status").asString(""))
                    ? BillerResult.SUCCESS
                    : BillerResult.FAILED;
            String ts = tx.hasNonNull("callbackTimestamp")
                    ? tx.path("callbackTimestamp").asString("")
                    : tx.path("acceptedAt").asString("");
            records.add(new SettlementRecord(
                    BILLER_CODE,
                    reference,
                    tx.path("billerReference").asString(""),
                    amount,
                    tx.path("currency").asString("EGP"),
                    status,
                    parseInstantOrNow(ts)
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
}
