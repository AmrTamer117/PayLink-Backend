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
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
public class ElectroCoAdapter extends AbstractHttpBillerAdapter {

    public static final String BILLER_CODE = "ELECTROCO";
    private static final String BILLER_LABEL = "ElectroCo";

    private final ObjectMapper objectMapper;

    public ElectroCoAdapter(
            ConfigurationService configurationService,
            ObjectMapper objectMapper,
            @Value("${paylink.billers.electroco.base-url:http://localhost:8081}") String baseUrl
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
            throw new InvalidRequestException("ElectroCo inquiry request is required");
        }
        String meterNumber = request.getInput("meterNumber", "meter_number");
        if (meterNumber == null) {
            throw new InvalidRequestException("meterNumber is required for ElectroCo inquiry");
        }

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/bills/" + urlEncode(meterNumber)))
                .timeout(resolveTimeout())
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
            BigDecimal amountDue = parseMoney(root.path("amountDue").asString("0.00"));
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
            throw new BillerIntegrationException(
                    "Failed to communicate with ElectroCo: " + SensitiveDataMasker.mask(ex.getMessage())
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BillerIntegrationException("ElectroCo bill inquiry was interrupted");
        }
    }

    @Override
    public BillerPaymentResponse pay(BillerPaymentRequest request) {
        validateCommonPaymentFields(request, BILLER_LABEL);
        String meterNumber = request.getInput("meterNumber", "meter_number");
        if (meterNumber == null) {
            throw new InvalidRequestException("meterNumber is required for ElectroCo payment");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reference", request.paymentReference());
        payload.put("meterNumber", meterNumber);
        payload.put("amount", formatMoney(request.amount()));

        String jsonBody = objectMapper.writeValueAsString(payload);
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/payments"))
                .timeout(resolveTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();

        return executePaymentHttpCall(request.paymentReference(), httpRequest, "payment");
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

        return executePaymentHttpCall(paymentReference, httpRequest, "status query");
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
            if (paymentRef.isBlank()) {
                throw new InvalidRequestException("Missing payment reference in ElectroCo CSV settlement row");
            }
            BigDecimal amount;
            Instant paidAt;
            try {
                amount = parseMoney(cols.get(3).trim());
                paidAt = Instant.parse(cols.get(6).trim());
            } catch (RuntimeException ex) {
                throw new InvalidRequestException("Invalid amount or timestamp in ElectroCo CSV settlement row: "
                        + line);
            }
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                throw new InvalidRequestException("Settlement amount must be positive in ElectroCo CSV row: " + line);
            }
            BillerResult status = "SUCCESS".equalsIgnoreCase(cols.get(5).trim())
                    ? BillerResult.SUCCESS
                    : BillerResult.FAILED;
            records.add(new SettlementRecord(
                    BILLER_CODE,
                    paymentRef,
                    cols.get(1).trim(),
                    amount,
                    cols.get(4).trim(),
                    status,
                    paidAt
            ));
        }
        return List.copyOf(records);
    }

    private BillerPaymentResponse executePaymentHttpCall(
            String paymentReference,
            HttpRequest httpRequest,
            String operationName
    ) {
        try {
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            return mapPaymentHttpResponse(paymentReference, response);
        } catch (HttpTimeoutException ex) {
            log.warn("ElectroCo {} timed out for ref={}", operationName, paymentReference);
            return timeoutResponse(paymentReference, BILLER_LABEL);
        } catch (IOException ex) {
            log.warn("ElectroCo {} network error for ref={}: {}",
                    operationName, paymentReference, SensitiveDataMasker.mask(ex.getMessage()));
            return timeoutResponse(paymentReference, BILLER_LABEL);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return timeoutResponse(paymentReference, BILLER_LABEL);
        }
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
        return new BillerPaymentResponse(
                BILLER_CODE, paymentRef, null, BillerResult.FAILED,
                normalizeErrorReason(errorCode), errorCode, sanitized, Instant.now()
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
}
