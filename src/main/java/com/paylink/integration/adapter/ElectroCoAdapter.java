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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
public class ElectroCoAdapter extends AbstractHttpBillerAdapter {

    public static final String BILLER_CODE = "ELECTROCO";
    private static final String BILLER_LABEL = "ElectroCo";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String SIGNATURE_HEADER = "X-ElectroCo-Signature";
    private static final String TIMESTAMP_HEADER = "X-ElectroCo-Timestamp";
    private static final String DEFAULT_SHARED_SECRET = "dev-only-electroco-local-secret";
    private static final BigDecimal PIASTERS_PER_EGP = BigDecimal.valueOf(100);

    private final ObjectMapper objectMapper;
    private final String sharedSecret;

    public ElectroCoAdapter(
            ConfigurationService configurationService,
            ObjectMapper objectMapper,
            String baseUrl
    ) {
        this(configurationService, objectMapper, baseUrl, DEFAULT_SHARED_SECRET);
    }

    @Autowired
    public ElectroCoAdapter(
            ConfigurationService configurationService,
            ObjectMapper objectMapper,
            @Value("${paylink.billers.electroco.base-url:http://localhost:8081}") String baseUrl,
            @Value("${paylink.billers.electroco.shared-secret:dev-only-electroco-local-secret}") String sharedSecret
    ) {
        super(configurationService, baseUrl);
        this.objectMapper = objectMapper;
        this.sharedSecret = sharedSecret;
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
        String meterNumber = request.getInput("meterNumber", "meter_number", "meter_ref");
        if (meterNumber == null) {
            throw new InvalidRequestException("meterNumber is required for ElectroCo inquiry");
        }

        String path = "/api/v2/bills/" + urlEncode(meterNumber);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(resolveTimeout())
                .header("Accept", "application/json")
                .GET();
        applySignatureHeaders(builder, "GET", path, "");

        try {
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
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
            BigDecimal amountDue = piastersToMoney(root.path("amount_piasters").asLong(0L));
            return new BillerInquiryResponse(
                    BILLER_CODE,
                    root.path("meter_ref").asString(meterNumber),
                    root.path("customer_name").asString(""),
                    amountDue,
                    root.path("currency").asString("EGP"),
                    root.path("billing_month").asString(""),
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
        String meterNumber = request.getInput("meterNumber", "meter_number", "meter_ref");
        if (meterNumber == null) {
            throw new InvalidRequestException("meterNumber is required for ElectroCo payment");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tx_ref", request.paymentReference());
        payload.put("meter_ref", meterNumber);
        payload.put("amount_piasters", moneyToPiasters(request.amount()));

        String path = "/api/v2/payments";
        String jsonBody = objectMapper.writeValueAsString(payload);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(resolveTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        applySignatureHeaders(builder, "POST", path, jsonBody);

        return executePaymentHttpCall(request.paymentReference(), builder.build(), "payment");
    }

    @Override
    public BillerPaymentResponse queryStatus(String paymentReference) {
        if (paymentReference == null || paymentReference.isBlank()) {
            throw new InvalidRequestException("paymentReference is required");
        }

        String path = "/api/v2/payments/" + urlEncode(paymentReference);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(resolveTimeout())
                .header("Accept", "application/json")
                .GET();
        applySignatureHeaders(builder, "GET", path, "");

        return executePaymentHttpCall(paymentReference, builder.build(), "status query");
    }

    @Override
    public List<SettlementRecord> parseSettlementFile(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            return List.of();
        }
        List<SettlementRecord> records = new ArrayList<>();
        String[] lines = rawContent.split("\\r?\\n");
        boolean headerSkipped = false;
        boolean v1DecimalHeader = false;
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            if (!headerSkipped) {
                headerSkipped = true;
                String lower = line.toLowerCase();
                if (lower.startsWith("tx_ref,")) {
                    continue;
                }
                if (lower.startsWith("reference,")) {
                    v1DecimalHeader = true;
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
                String rawAmount = cols.get(3).trim();
                amount = parseSettlementAmount(rawAmount, v1DecimalHeader);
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

    private BigDecimal parseSettlementAmount(String rawAmount, boolean v1DecimalHeader) {
        if (v1DecimalHeader || rawAmount.contains(".")) {
            return parseMoney(rawAmount);
        }
        return piastersToMoney(Long.parseLong(rawAmount));
    }

    private void applySignatureHeaders(HttpRequest.Builder builder, String method, String path, String rawBody) {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String canonical = timestamp + "." + method.toUpperCase() + "." + path + "." + (rawBody != null ? rawBody : "");
        String signature = computeHmacSha256Hex(canonical);
        builder.header(TIMESTAMP_HEADER, timestamp);
        builder.header(SIGNATURE_HEADER, signature);
    }

    private String computeHmacSha256Hex(String data) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            SecretKeySpec keySpec = new SecretKeySpec(sharedSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
            mac.init(keySpec);
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new BillerIntegrationException("Failed to sign ElectroCo request");
        }
    }

    private long moneyToPiasters(BigDecimal amount) {
        return amount.multiply(PIASTERS_PER_EGP)
                .setScale(0, RoundingMode.UNNECESSARY)
                .longValueExact();
    }

    private BigDecimal piastersToMoney(long piasters) {
        return BigDecimal.valueOf(piasters, 2);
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
            String billerRef = textOrNull(root, "biller_tx_ref");
            Instant paidAt = parseInstantOrNow(textOrNull(root, "paid_at"));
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
            case "UNAUTHORIZED" -> "ElectroCo authentication failed";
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