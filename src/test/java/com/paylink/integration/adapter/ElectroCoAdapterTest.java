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
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ElectroCoAdapterTest {

    private static final String TEST_SECRET = "test-electroco-secret";

    @Mock
    private ConfigurationService configurationService;

    private HttpServer server;
    private ElectroCoAdapter adapter;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        lenient().when(configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS)).thenReturn(5);
        adapter = new ElectroCoAdapter(configurationService, new ObjectMapper(), baseUrl, TEST_SECRET);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void pay_ValidBill_SignsExactHmacAndConvertsNonRoundPiasters() {
        server.createContext("/api/v2/payments", exchange -> {
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String timestamp = exchange.getRequestHeaders().getFirst("X-ElectroCo-Timestamp");
            String actualSig = exchange.getRequestHeaders().getFirst("X-ElectroCo-Signature");
            String canonical = timestamp + ".POST./api/v2/payments." + requestBody;
            String expectedSig = computeExpectedHmac(canonical, TEST_SECRET);

            assertThat(actualSig).isEqualTo(expectedSig);
            assertThat(requestBody).contains("\"amount_piasters\":1235");

            String json = """
                    {
                      "tx_ref": "PAY-ELC-1235",
                      "biller_tx_ref": "ELC-V2-000002",
                      "meter_ref": "10000001",
                      "amount_piasters": 1235,
                      "currency": "EGP",
                      "status": "SUCCESS",
                      "paid_at": "2026-12-16T18:05:00Z"
                    }
                    """;
            sendJson(exchange, 200, json);
        });

        BillerPaymentResponse response = adapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-ELC-1235", new BigDecimal("12.35"), "EGP", Map.of("meterNumber", "10000001")
        ));

        assertThat(response.result()).isEqualTo(BillerResult.SUCCESS);
        assertThat(response.billerReference()).isEqualTo("ELC-V2-000002");
    }

    @Test
    void inquire_NonRoundPiasters_ReturnsExactScale2BigDecimal() {
        server.createContext("/api/v2/bills/10000002", exchange -> {
            String timestamp = exchange.getRequestHeaders().getFirst("X-ElectroCo-Timestamp");
            String actualSig = exchange.getRequestHeaders().getFirst("X-ElectroCo-Signature");
            String canonical = timestamp + ".GET./api/v2/bills/10000002.";
            assertThat(actualSig).isEqualTo(computeExpectedHmac(canonical, TEST_SECRET));

            String json = """
                    {
                      "meter_ref": "10000002",
                      "customer_name": "Mona Ali (Mock)",
                      "amount_piasters": 1235,
                      "currency": "EGP",
                      "billing_month": "2026-12",
                      "status": "UNPAID"
                    }
                    """;
            sendJson(exchange, 200, json);
        });

        BillerInquiryResponse response = adapter.inquire(
                new BillerInquiryRequest("ELECTROCO", Map.of("meterNumber", "10000002"))
        );

        assertThat(response.amountDue()).isEqualTo(new BigDecimal("12.35"));
        assertThat(response.amountDue().scale()).isEqualTo(2);
    }

    @Test
    void inquire_ValidMeter_ReturnsExactScale2AmountAndReadsTimeoutFromConfig() {
        server.createContext("/api/v2/bills/10000001", exchange -> {
            assertThat(exchange.getRequestHeaders().getFirst("X-ElectroCo-Signature")).isNotBlank();
            assertThat(exchange.getRequestHeaders().getFirst("X-ElectroCo-Timestamp")).isNotBlank();
            String json = """
                    {
                      "meter_ref": "10000001",
                      "customer_name": "Ahmed Hassan (Mock)",
                      "amount_piasters": 35000,
                      "currency": "EGP",
                      "billing_month": "2026-12",
                      "status": "UNPAID"
                    }
                    """;
            sendJson(exchange, 200, json);
        });

        BillerInquiryResponse response = adapter.inquire(
                new BillerInquiryRequest("ELECTROCO", Map.of("meterNumber", "10000001"))
        );

        assertThat(response.billerCode()).isEqualTo("ELECTROCO");
        assertThat(response.accountIdentifier()).isEqualTo("10000001");
        assertThat(response.customerName()).isEqualTo("Ahmed Hassan (Mock)");
        assertThat(response.amountDue()).isEqualTo(new BigDecimal("350.00"));
        assertThat(response.amountDue().scale()).isEqualTo(2);
        assertThat(response.currency()).isEqualTo("EGP");
        assertThat(response.billingPeriod()).isEqualTo("2026-12");
        assertThat(response.status()).isEqualTo("UNPAID");
        verify(configurationService).getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS);
    }

    @Test
    void inquire_UnknownMeter404_ThrowsResourceNotFoundException() {
        server.createContext("/api/v2/bills/99999999", exchange ->
                sendJson(exchange, 404, "{\"error\":\"BILL_NOT_FOUND\",\"message\":\"No bill found\"}"));

        assertThatThrownBy(() -> adapter.inquire(
                new BillerInquiryRequest("ELECTROCO", Map.of("meterNumber", "99999999"))
        )).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void inquire_Server500_ThrowsCleanBillerIntegrationExceptionWithoutLeakingBody() {
        server.createContext("/api/v2/bills/10000001", exchange -> sendJson(
                exchange,
                500,
                "{\"error\":\"INTERNAL_ERROR\",\"stackTrace\":\"java.sql.SQLException: internal db host 10.0.0.5\"}"
        ));

        assertThatThrownBy(() -> adapter.inquire(
                new BillerInquiryRequest("ELECTROCO", Map.of("meterNumber", "10000001"))
        ))
                .isInstanceOf(BillerIntegrationException.class)
                .hasMessageNotContaining("SQLException")
                .hasMessageNotContaining("10.0.0.5");
    }

    @Test
    void pay_ValidBill_ReturnsSuccessWithBillerReference() {
        server.createContext("/api/v2/payments", exchange -> {
            assertThat(exchange.getRequestHeaders().getFirst("X-ElectroCo-Signature")).isNotBlank();
            assertThat(exchange.getRequestHeaders().getFirst("X-ElectroCo-Timestamp")).isNotBlank();
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(requestBody).contains("\"tx_ref\":\"PAY-ELC-001\"");
            assertThat(requestBody).contains("\"meter_ref\":\"10000001\"");
            assertThat(requestBody).contains("\"amount_piasters\":35000");

            String json = """
                    {
                      "tx_ref": "PAY-ELC-001",
                      "biller_tx_ref": "ELC-V2-000001",
                      "meter_ref": "10000001",
                      "amount_piasters": 35000,
                      "currency": "EGP",
                      "status": "SUCCESS",
                      "paid_at": "2026-12-16T18:00:00Z"
                    }
                    """;
            sendJson(exchange, 200, json);
        });

        BillerPaymentResponse response = adapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-ELC-001", new BigDecimal("350.00"), "EGP", Map.of("meterNumber", "10000001")
        ));

        assertThat(response.result()).isEqualTo(BillerResult.SUCCESS);
        assertThat(response.billerReference()).isEqualTo("ELC-V2-000001");
        assertThat(response.paymentReference()).isEqualTo("PAY-ELC-001");
        assertThat(response.failureReason()).isNull();
    }

    @Test
    void pay_ResponseExceedsConfiguredTimeout_ReturnsBillerResultTimeoutCleanly() {
        when(configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS)).thenReturn(1);
        server.createContext("/api/v2/payments", exchange -> {
            try {
                Thread.sleep(2200L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            sendJson(exchange, 200, "{\"status\":\"SUCCESS\"}");
        });

        BillerPaymentResponse response = adapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-ELC-TIMEOUT", new BigDecimal("350.00"), "EGP", Map.of("meterNumber", "10000001")
        ));

        assertThat(response.result()).isEqualTo(BillerResult.TIMEOUT);
        assertThat(response.errorCode()).isEqualTo("BILLER_TIMEOUT");
        assertThat(response.failureReason()).isNotBlank();
    }

    @Test
    void pay_Http503Outage_ReturnsFailedAndMasksSecretsWithoutLeakingInternals() {
        server.createContext("/api/v2/payments", exchange -> sendJson(
                exchange,
                503,
                "{\"error\":\"SERVICE_UNAVAILABLE\",\"message\":\"Internal node crash\",\"apiKey\":\"secret-123\"}"
        ));

        BillerPaymentResponse response = adapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-ELC-503", new BigDecimal("350.00"), "EGP", Map.of("meterNumber", "10000001")
        ));

        assertThat(response.result()).isEqualTo(BillerResult.FAILED);
        assertThat(response.errorCode()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(response.failureReason()).doesNotContain("Internal node crash").doesNotContain("secret-123");
        assertThat(response.sanitizedRawResponse()).doesNotContain("secret-123").contains("***MASKED***");
    }

    @Test
    void pay_Http500And400Errors_MapCleanlyWithoutLeakingInternalDetails() {
        server.createContext("/api/v2/payments", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("PAY-500")) {
                sendJson(exchange, 500, "{\"error\":\"INTERNAL_ERROR\",\"message\":\"NullPointerException at line 99\"}");
            } else {
                sendJson(exchange, 400, "{\"error\":\"INVALID_REQUEST\",\"message\":\"raw internal validation detail\"}");
            }
        });

        BillerPaymentResponse err500 = adapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-500", new BigDecimal("100.00"), "EGP", Map.of("meterNumber", "10000001")
        ));
        BillerPaymentResponse err400 = adapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-400", new BigDecimal("100.00"), "EGP", Map.of("meterNumber", "10000001")
        ));

        assertThat(err500.result()).isEqualTo(BillerResult.FAILED);
        assertThat(err500.failureReason()).doesNotContain("NullPointerException");
        assertThat(err400.result()).isEqualTo(BillerResult.FAILED);
        assertThat(err400.errorCode()).isEqualTo("INVALID_REQUEST");
        assertThat(err400.failureReason()).doesNotContain("raw internal validation detail");
    }

    @Test
    void queryStatus_FoundAndNotFound_ReturnsNormalizedResult() {
        server.createContext("/api/v2/payments/PAY-ELC-001", exchange -> sendJson(
                exchange,
                200,
                "{\"tx_ref\":\"PAY-ELC-001\",\"biller_tx_ref\":\"ELC-V2-000001\","
                        + "\"status\":\"SUCCESS\",\"paid_at\":\"2026-12-16T18:00:00Z\"}"
        ));
        server.createContext("/api/v2/payments/PAY-MISSING", exchange -> sendJson(
                exchange,
                404,
                "{\"error\":\"PAYMENT_NOT_FOUND\",\"message\":\"No payment found\"}"
        ));

        BillerPaymentResponse found = adapter.queryStatus("PAY-ELC-001");
        BillerPaymentResponse missing = adapter.queryStatus("PAY-MISSING");

        assertThat(found.result()).isEqualTo(BillerResult.SUCCESS);
        assertThat(found.billerReference()).isEqualTo("ELC-V2-000001");
        assertThat(missing.result()).isEqualTo(BillerResult.FAILED);
        assertThat(missing.errorCode()).isEqualTo("PAYMENT_NOT_FOUND");
    }

    @Test
    void parseSettlementFile_ElectroCoCsv_ParsesExactBigDecimalRecords() {
        String csv = """
                tx_ref,biller_tx_ref,meter_ref,amount_piasters,currency,status,paid_at
                PAY-ELC-001,ELC-V2-000001,10000001,35000,EGP,SUCCESS,2026-12-16T18:00:00Z
                PAY-ELC-002,ELC-V2-000002,10000002,12550,EGP,SUCCESS,2026-12-16T18:05:00Z
                """;

        List<SettlementRecord> records = adapter.parseSettlementFile(csv);

        assertThat(records).hasSize(2);
        assertThat(records.get(0).billerCode()).isEqualTo("ELECTROCO");
        assertThat(records.get(0).paymentReference()).isEqualTo("PAY-ELC-001");
        assertThat(records.get(0).billerReference()).isEqualTo("ELC-V2-000001");
        assertThat(records.get(0).amount()).isEqualTo(new BigDecimal("350.00"));
        assertThat(records.get(0).amount().scale()).isEqualTo(2);
        assertThat(records.get(0).status()).isEqualTo(BillerResult.SUCCESS);
        assertThat(records.get(1).amount()).isEqualTo(new BigDecimal("125.50"));
    }

    @Test
    void parseSettlementFile_HeaderOnlyCsv_ReturnsEmptyList() {
        String headerOnly = "tx_ref,biller_tx_ref,meter_ref,amount_piasters,currency,status,paid_at\n";

        assertThat(adapter.parseSettlementFile(headerOnly)).isEmpty();
        assertThat(adapter.parseSettlementFile("  ")).isEmpty();
    }

    @Test
    void parseSettlementFile_QuotedFieldsFailedStatusAndMalformedRows_ValidatedCorrectly() {
        String csv = "tx_ref,biller_tx_ref,meter_ref,amount_piasters,currency,status,paid_at\n"
                + "\n"
                + "\"PAY-ELC-Q1\",\"ELC-\"\"01\"\"\",10000001,25000,EGP,FAILED,2026-12-16T18:00:00Z\n";
        List<SettlementRecord> parsed = adapter.parseSettlementFile(csv);
        assertThat(parsed).hasSize(1);
        assertThat(parsed.get(0).billerReference()).isEqualTo("ELC-\"01\"");
        assertThat(parsed.get(0).status()).isEqualTo(BillerResult.FAILED);

        assertThatThrownBy(() -> adapter.parseSettlementFile("ONLY,THREE,COLS"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> adapter.parseSettlementFile(
                ",ELC-1,10000001,10000,EGP,SUCCESS,2026-12-16T18:00:00Z"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> adapter.parseSettlementFile(
                "PAY-1,ELC-1,10000001,-1000,EGP,SUCCESS,2026-12-16T18:00:00Z"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> adapter.parseSettlementFile(
                "PAY-1,ELC-1,10000001,abc,EGP,SUCCESS,2026-12-16T18:00:00Z"))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void payAndInquire_MeterNotFoundNonSuccess2xxTimeoutIoAndValidationGuards_WorkCleanly() {
        ElectroCoAdapter trailingSlashAdapter = new ElectroCoAdapter(
                configurationService,
                new ObjectMapper(),
                "http://127.0.0.1:" + server.getAddress().getPort() + "/",
                TEST_SECRET
        );

        // AbstractHttpBillerAdapter & ElectroCo validation guards
        assertThatThrownBy(() -> trailingSlashAdapter.inquire(null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> trailingSlashAdapter.inquire(new BillerInquiryRequest("ELECTROCO", Map.of())))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> trailingSlashAdapter.pay(null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> trailingSlashAdapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "  ", new BigDecimal("10.00"), "EGP", Map.of("meterNumber", "1")
        ))).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> trailingSlashAdapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-0", BigDecimal.ZERO, "EGP", Map.of("meterNumber", "1")
        ))).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> trailingSlashAdapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-NOMETER", new BigDecimal("10.00"), "EGP", Map.of()
        ))).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> trailingSlashAdapter.queryStatus("   ")).isInstanceOf(InvalidRequestException.class);

        server.createContext("/api/v2/payments", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (body.contains("PAY-NOTFOUND")) {
                sendJson(exchange, 404, "{\"error\":\"METER_NOT_FOUND\"}");
            } else if (body.contains("PAY-NONJSON")) {
                sendJson(exchange, 502, "<html>bad gateway</html>");
            } else {
                sendJson(exchange, 200, "{\"status\":\"DECLINED\",\"biller_tx_ref\":\"\",\"paid_at\":\"bad-ts\"}");
            }
        });
        server.createContext("/api/v2/bills/SLOW_METER", exchange -> {
            try {
                Thread.sleep(2200L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            sendJson(exchange, 200, "{}");
        });

        BillerPaymentResponse meterNotFound = trailingSlashAdapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-NOTFOUND", new BigDecimal("100.00"), "EGP", Map.of("meterNumber", "1")
        ));
        assertThat(meterNotFound.result()).isEqualTo(BillerResult.FAILED);
        assertThat(meterNotFound.failureReason()).containsIgnoringCase("meter number");

        BillerPaymentResponse nonJson = trailingSlashAdapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-NONJSON", new BigDecimal("100.00"), "EGP", Map.of("meterNumber", "1")
        ));
        assertThat(nonJson.result()).isEqualTo(BillerResult.FAILED);
        assertThat(nonJson.errorCode()).isEqualTo("HTTP_502");

        BillerPaymentResponse declined200 = trailingSlashAdapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-DECLINED", new BigDecimal("100.00"), "EGP", Map.of("meterNumber", "1")
        ));
        assertThat(declined200.result()).isEqualTo(BillerResult.FAILED);
        assertThat(declined200.errorCode()).isEqualTo("ELECTROCO_PAYMENT_REJECTED");

        when(configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS)).thenReturn(1);
        assertThatThrownBy(() -> trailingSlashAdapter.inquire(
                new BillerInquiryRequest("ELECTROCO", Map.of("meterNumber", "SLOW_METER"))
        )).isInstanceOf(BillerIntegrationException.class).hasMessageContaining("timed out");

        // Network IO errors after server stops
        server.stop(0);
        server = null;
        assertThatThrownBy(() -> trailingSlashAdapter.inquire(
                new BillerInquiryRequest("ELECTROCO", Map.of("meterNumber", "10000001"))
        )).isInstanceOf(BillerIntegrationException.class);
        BillerPaymentResponse ioPay = trailingSlashAdapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-IO", new BigDecimal("50.00"), "EGP", Map.of("meterNumber", "10000001")
        ));
        assertThat(ioPay.result()).isEqualTo(BillerResult.TIMEOUT);
    }

    private String computeExpectedHmac(String canonical, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute test HMAC", ex);
        }
    }

    private void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}