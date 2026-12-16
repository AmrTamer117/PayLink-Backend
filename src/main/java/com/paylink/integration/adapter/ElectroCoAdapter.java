package com.paylink.integration.adapter;

import com.paylink.common.exception.BillerIntegrationException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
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
import java.net.URLEncoder;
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

@Slf4j
@Component
public class ElectroCoAdapter implements BillerAdapter {

    public static final String BILLER_CODE = "ELECTROCO";
    private static final int MONEY_SCALE = 2;

    private final ConfigurationService configurationService;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final HttpClient httpClient;

    public ElectroCoAdapter(
            ConfigurationService configurationService,
            ObjectMapper objectMapper,
            @Value("${paylink.billers.electroco.base-url:http://localhost:8081}") String baseUrl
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
            throw new InvalidRequestException("ElectroCo inquiry request is required");
        }
        String meterNumber = request.getInput("meterNumber", "meter_number");
        if (meterNumber == null) {
            throw new InvalidRequestException("meterNumber is required for ElectroCo inquiry");
        }

        Duration timeout = resolveTimeout();
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/bills/" + urlEncode(meterNumber)))
                .timeout(timeout)
                .header("Accept", "application/json")
                .GET()
                .build();

        try {
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            String sanitized = SensitiveDataMasker.mask(response.body());
            if (response.statusCode() == 404) {
                throw new ResourceNotFoundException("No electricity bill found for meter number: " + meterNumber);
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new BillerIntegrationException(
                        "ElectroCo inquiry failed with HTTP " + response.statusCode()
                );
            }

            JsonNode root = objectMapper.readTree(response.body());
            BigDecimal amountDue = new BigDecimal(root.path("amountDue").asString("0.00"))
                    .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            return new BillerInquiryResponse(
                    BILLER_CODE,
                    root.path("meterNumber").asString(meterNumber),
                    root.path("customerName").asString(""),
                    amountDue,
                    root.path("currency").asString("EGP"),
                    root.path("billingMonth").asString(""),
                    root.path("status").asString("UNPAID"),
                    sanitized
            );
        } catch (HttpTimeoutException ex) {
            log.warn("ElectroCo inquiry timed out for meter={}", meterNumber);
            throw BillerIntegrationException.timeout("ElectroCo bill inquiry timed out");
        } catch (IOException ex) {
            throw new BillerIntegrationException("Failed to communicate with ElectroCo: " + ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BillerIntegrationException("ElectroCo bill inquiry was interrupted");
        }
    }

    @Override
    public BillerPaymentResponse pay(BillerPaymentRequest request) {
        if (request == null) {
            throw new InvalidRequestException("ElectroCo payment request is required");
        }
        String meterNumber = request.getInput("meterNumber", "meter_number");
        if (meterNumber == null) {
            throw new InvalidRequestException("meterNumber is required for ElectroCo payment");
        }
        if (request.paymentReference() == null || request.paymentReference().isBlank()) {
            throw new InvalidRequestException("paymentReference is required for ElectroCo payment");
        }
        if (request.amount() == null || request.amount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException("amount must be positive for ElectroCo payment");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reference", request.paymentReference());
        payload.put("meterNumber", meterNumber);
        payload.put("amount", request.amount().setScale(MONEY_SCALE, RoundingMode.HALF_UP).toPlainString());

        String jsonBody = objectMapper.writeValueAsString(payload);
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/payments"))
                .timeout(resolveTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();

        try {
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            return mapPaymentHttpResponse(request.paymentReference(), response);
        } catch (HttpTimeoutException ex) {
            log.warn("ElectroCo payment timed out for ref={}", request.paymentReference());
            return timeoutResponse(request.paymentReference());
        } catch (IOException ex) {
            log.warn("ElectroCo network failure for ref={}: {}", request.paymentReference(), ex.getMessage());
            return new BillerPaymentResponse(
                    BILLER_CODE,
                    request.paymentReference(),
                    null,
                    BillerResult.TIMEOUT,
                    "Unable to confirm payment with ElectroCo due to a communication error",
                    "BILLER_COMMUNICATION_ERROR",
                    SensitiveDataMasker.mask(ex.getMessage()),
                    Instant.now()
            );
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

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/payments/" + urlEncode(paymentReference)))
                .timeout(resolveTimeout())
                .header("Accept", "application/json")
                .GET()
                .build();

        try {
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            return mapPaymentHttpResponse(paymentReference, response);
        } catch (HttpTimeoutException ex) {
            log.warn("ElectroCo status query timed out for ref={}", paymentReference);
            return timeoutResponse(paymentReference);
        } catch (IOException ex) {
            log.warn("ElectroCo status query network error for ref={}: {}", paymentReference, ex.getMessage());
            return timeoutResponse(paymentReference);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return timeoutResponse(paymentReference);
        }
    }

    @Override
    public List<SettlementRecord> parseSettlementFile(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            return List.of();
        }
        List<SettlementRecord> records = new ArrayList<>();
        String[] lines = rawContent.split("\\r?\\n");
        boolean headerSkipped = false;
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            if (!headerSkipped) {
                headerSkipped = true;
                if (line.toLowerCase().startsWith("reference,")) {
                    continue;
                }
            }
            List<String> cols = parseCsvLine(line);
            if (cols.size() < 7) {
                throw new InvalidRequestException("Invalid ElectroCo CSV settlement row: " + line);
            }
            String paymentRef = cols.get(0).trim();
            String billerRef = cols.get(1).trim();
            BigDecimal amount = new BigDecimal(cols.get(3).trim()).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            String currency = cols.get(4).trim();
            BillerResult status = "SUCCESS".equalsIgnoreCase(cols.get(5).trim())
                    ? BillerResult.SUCCESS
                    : BillerResult.FAILED;
            Instant paidAt = Instant.parse(cols.get(6).trim());

            records.add(new SettlementRecord(
                    BILLER_CODE, paymentRef, billerRef, amount, currency, status, paidAt
            ));
        }
        return List.copyOf(records);
    }

    private BillerPaymentResponse mapPaymentHttpResponse(String paymentRef, HttpResponse<String> response) {
        String body = response.body() != null ? response.body() : "";
        String sanitized = SensitiveDataMasker.mask(body);
        JsonNode root = tryParseJson(body);

        if (response.statusCode() >= 200 && response.statusCode() < 300 && root != null) {
            String status = root.path("status").asString("");
            String billerRef = textOrNull(root, "billerReference");
            Instant paidAt = parseInstantOrNow(textOrNull(root, "paidAt"));
            if ("SUCCESS".equalsIgnoreCase(status)) {
                return new BillerPaymentResponse(
                        BILLER_CODE, paymentRef, billerRef, BillerResult.SUCCESS,
                        null, null, sanitized, paidAt
                );
            }
            return new BillerPaymentResponse(
                    BILLER_CODE, paymentRef, billerRef, BillerResult.FAILED,
                    "ElectroCo did not confirm the electricity payment",
                    "ELECTROCO_PAYMENT_REJECTED", sanitized, paidAt
            );
        }

        String errorCode = root != null ? root.path("error").asString("HTTP_" + response.statusCode())
                : "HTTP_" + response.statusCode();
        String normalizedReason = normalizeErrorReason(errorCode);
        return new BillerPaymentResponse(
                BILLER_CODE, paymentRef, null, BillerResult.FAILED,
                normalizedReason, errorCode, sanitized, Instant.now()
        );
    }

    private String normalizeErrorReason(String errorCode) {
        return switch (errorCode) {
            case "METER_NOT_FOUND", "BILL_NOT_FOUND" -> "Electricity meter number was not found at ElectroCo";
            case "PAYMENT_NOT_FOUND" -> "Payment record was not found at ElectroCo";
            case "SERVICE_UNAVAILABLE" -> "ElectroCo service is temporarily unavailable. Please try again later.";
            case "INVALID_REQUEST" -> "Invalid electricity bill payment details submitted";
            default -> "ElectroCo declined the electricity bill payment";
        };
    }

    private BillerPaymentResponse timeoutResponse(String paymentReference) {
        return new BillerPaymentResponse(
                BILLER_CODE,
                paymentReference,
                null,
                BillerResult.TIMEOUT,
                "ElectroCo did not respond within the allowed timeout; payment status is unknown",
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

    private String textOrNull(JsonNode node, String field) {
        JsonNode child = node.get(field);
        if (child == null || child.isNull()) {
            return null;
        }
        String text = child.asString();
        return (text == null || text.isBlank()) ? null : text;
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

    private List<String> parseCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (inQuotes) {
                if (ch == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else if (ch == '"') {
                    inQuotes = false;
                } else {
                    current.append(ch);
                }
            } else if (ch == '"') {
                inQuotes = true;
            } else if (ch == ',') {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        fields.add(current.toString());
        return fields;
    }

    private String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String trimTrailingSlash(String url) {
        if (url != null && url.endsWith("/")) {
            return url.substring(0, url.length() - 1);
        }
        return url;
    }
}
