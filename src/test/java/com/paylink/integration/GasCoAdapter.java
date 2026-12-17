package com.paylink.integration;

import com.paylink.common.exception.BillerIntegrationException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.model.BillerResult;
import com.paylink.common.service.ConfigurationService;
import com.paylink.integration.adapter.BillerAdapter;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.dto.SettlementRecord;
import org.springframework.beans.factory.annotation.Value;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sample 4th biller adapter (GasCo) registered purely in the test suite to prove Hard Case #8
 * (NFR-06 plug-and-play extensibility): adding a new biller requires ZERO changes to
 * BillerAdapterFactory, wallet, payment, fee, or notification production code.
 */
public class GasCoAdapter implements BillerAdapter {

    public static final String BILLER_CODE = "GASCO";

    private final ConfigurationService configurationService;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final HttpClient httpClient;

    public GasCoAdapter(
            ConfigurationService configurationService,
            ObjectMapper objectMapper,
            @Value("${paylink.billers.gasco.base-url:http://127.0.0.1:18084}") String baseUrl
    ) {
        this.configurationService = configurationService;
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.httpClient = HttpClient.newBuilder().build();
    }

    @Override
    public String billerCode() {
        return BILLER_CODE;
    }

    @Override
    public BillerInquiryResponse inquire(BillerInquiryRequest request) {
        String contractNumber = request.getInput("contractNumber", "contract_number");
        if (contractNumber == null || contractNumber.isBlank()) {
            throw new InvalidRequestException("contractNumber is required for GasCo inquiry");
        }
        HttpRequest httpReq = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/gas/bills/"
                        + URLEncoder.encode(contractNumber, StandardCharsets.UTF_8)))
                .timeout(resolveTimeout())
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            HttpResponse<String> resp = httpClient.send(httpReq, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new BillerIntegrationException("GasCo inquiry failed with HTTP " + resp.statusCode());
            }
            JsonNode root = objectMapper.readTree(resp.body());
            BigDecimal due = new BigDecimal(root.path("dueAmount").asString("0.00"))
                    .setScale(2, RoundingMode.HALF_UP);
            return new BillerInquiryResponse(
                    BILLER_CODE,
                    root.path("contractNumber").asString(contractNumber),
                    root.path("subscriberName").asString(""),
                    due,
                    root.path("currency").asString("EGP"),
                    root.path("billingMonth").asString(""),
                    "UNPAID",
                    resp.body()
            );
        } catch (HttpTimeoutException ex) {
            throw BillerIntegrationException.timeout("GasCo inquiry timed out");
        } catch (IOException ex) {
            throw new BillerIntegrationException("GasCo inquiry I/O error: " + ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BillerIntegrationException("GasCo inquiry interrupted");
        }
    }

    @Override
    public BillerPaymentResponse pay(BillerPaymentRequest request) {
        String contractNumber = request.getInput("contractNumber", "contract_number");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("paymentRef", request.paymentReference());
        body.put("contractNumber", contractNumber);
        body.put("amount", request.amount().setScale(2, RoundingMode.HALF_UP).toPlainString());

        HttpRequest httpReq = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/gas/pay"))
                .timeout(resolveTimeout())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> resp = httpClient.send(httpReq, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return new BillerPaymentResponse(
                        BILLER_CODE, request.paymentReference(), null, BillerResult.FAILED,
                        "GasCo rejected payment (HTTP " + resp.statusCode() + ")",
                        "GAS_ERR", resp.body(), Instant.now()
                );
            }
            JsonNode root = objectMapper.readTree(resp.body());
            boolean paid = "PAID".equalsIgnoreCase(root.path("outcome").asString(""));
            return new BillerPaymentResponse(
                    BILLER_CODE,
                    request.paymentReference(),
                    root.path("gasReceipt").asString(null),
                    paid ? BillerResult.SUCCESS : BillerResult.FAILED,
                    paid ? null : "GasCo did not confirm payment",
                    paid ? null : "GAS_DECLINED",
                    resp.body(),
                    Instant.now()
            );
        } catch (HttpTimeoutException ex) {
            return new BillerPaymentResponse(
                    BILLER_CODE, request.paymentReference(), null, BillerResult.TIMEOUT,
                    "GasCo timed out", "BILLER_TIMEOUT", null, Instant.now()
            );
        } catch (IOException ex) {
            return new BillerPaymentResponse(
                    BILLER_CODE, request.paymentReference(), null, BillerResult.FAILED,
                    "GasCo I/O failure", "GAS_IO_ERROR", null, Instant.now()
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new BillerPaymentResponse(
                    BILLER_CODE, request.paymentReference(), null, BillerResult.TIMEOUT,
                    "GasCo payment interrupted", "BILLER_TIMEOUT", null, Instant.now()
            );
        }
    }

    @Override
    public BillerPaymentResponse queryStatus(String paymentReference) {
        return new BillerPaymentResponse(
                BILLER_CODE, paymentReference, null, BillerResult.TIMEOUT,
                "Status check not used in smoke test", "UNSUPPORTED", null, Instant.now()
        );
    }

    @Override
    public List<SettlementRecord> parseSettlementFile(String rawContent) {
        return List.of();
    }

    private Duration resolveTimeout() {
        int seconds = configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS);
        return Duration.ofSeconds(Math.max(seconds, 1));
    }
}
