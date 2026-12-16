package com.paylink.integration.adapter;

import com.paylink.common.exception.BillerIntegrationException;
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

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
        adapter = new ElectroCoAdapter(configurationService, new ObjectMapper(), baseUrl);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void inquire_ValidMeter_ReturnsExactScale2AmountAndReadsTimeoutFromConfig() {
        server.createContext("/api/v1/bills/10000001", exchange -> {
            String json = """
                    {
                      "meterNumber": "10000001",
                      "customerName": "Ahmed Hassan (Mock)",
                      "amountDue": "350.00",
                      "currency": "EGP",
                      "billingMonth": "2026-12",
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
        server.createContext("/api/v1/bills/99999999", exchange ->
                sendJson(exchange, 404, "{\"error\":\"BILL_NOT_FOUND\",\"message\":\"No bill found\"}"));

        assertThatThrownBy(() -> adapter.inquire(
                new BillerInquiryRequest("ELECTROCO", Map.of("meterNumber", "99999999"))
        )).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void inquire_Server500_ThrowsCleanBillerIntegrationExceptionWithoutLeakingBody() {
        server.createContext("/api/v1/bills/10000001", exchange -> sendJson(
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
        server.createContext("/api/v1/payments", exchange -> {
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(requestBody).contains("\"reference\":\"PAY-ELC-001\"");
            assertThat(requestBody).contains("\"meterNumber\":\"10000001\"");
            assertThat(requestBody).contains("\"amount\":\"350.00\"");

            String json = """
                    {
                      "reference": "PAY-ELC-001",
                      "billerReference": "ELC-000001",
                      "meterNumber": "10000001",
                      "amount": "350.00",
                      "currency": "EGP",
                      "status": "SUCCESS",
                      "paidAt": "2026-12-16T18:00:00Z"
                    }
                    """;
            sendJson(exchange, 200, json);
        });

        BillerPaymentResponse response = adapter.pay(new BillerPaymentRequest(
                "ELECTROCO", "PAY-ELC-001", new BigDecimal("350.00"), "EGP", Map.of("meterNumber", "10000001")
        ));

        assertThat(response.result()).isEqualTo(BillerResult.SUCCESS);
        assertThat(response.billerReference()).isEqualTo("ELC-000001");
        assertThat(response.paymentReference()).isEqualTo("PAY-ELC-001");
        assertThat(response.failureReason()).isNull();
    }

    @Test
    void pay_ResponseExceedsConfiguredTimeout_ReturnsBillerResultTimeoutCleanly() {
        when(configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS)).thenReturn(1);
        server.createContext("/api/v1/payments", exchange -> {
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
        server.createContext("/api/v1/payments", exchange -> sendJson(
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
        server.createContext("/api/v1/payments", exchange -> {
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
        server.createContext("/api/v1/payments/PAY-ELC-001", exchange -> sendJson(
                exchange,
                200,
                "{\"reference\":\"PAY-ELC-001\",\"billerReference\":\"ELC-000001\","
                        + "\"status\":\"SUCCESS\",\"paidAt\":\"2026-12-16T18:00:00Z\"}"
        ));
        server.createContext("/api/v1/payments/PAY-MISSING", exchange -> sendJson(
                exchange,
                404,
                "{\"error\":\"PAYMENT_NOT_FOUND\",\"message\":\"No payment found\"}"
        ));

        BillerPaymentResponse found = adapter.queryStatus("PAY-ELC-001");
        BillerPaymentResponse missing = adapter.queryStatus("PAY-MISSING");

        assertThat(found.result()).isEqualTo(BillerResult.SUCCESS);
        assertThat(found.billerReference()).isEqualTo("ELC-000001");
        assertThat(missing.result()).isEqualTo(BillerResult.FAILED);
        assertThat(missing.errorCode()).isEqualTo("PAYMENT_NOT_FOUND");
    }

    @Test
    void parseSettlementFile_ElectroCoCsv_ParsesExactBigDecimalRecords() {
        String csv = """
                reference,biller_reference,meter_number,amount,currency,status,paid_at
                PAY-ELC-001,ELC-000001,10000001,350.00,EGP,SUCCESS,2026-12-16T18:00:00Z
                PAY-ELC-002,ELC-000002,10000002,125.50,EGP,SUCCESS,2026-12-16T18:05:00Z
                """;

        List<SettlementRecord> records = adapter.parseSettlementFile(csv);

        assertThat(records).hasSize(2);
        assertThat(records.get(0).billerCode()).isEqualTo("ELECTROCO");
        assertThat(records.get(0).paymentReference()).isEqualTo("PAY-ELC-001");
        assertThat(records.get(0).billerReference()).isEqualTo("ELC-000001");
        assertThat(records.get(0).amount()).isEqualTo(new BigDecimal("350.00"));
        assertThat(records.get(0).amount().scale()).isEqualTo(2);
        assertThat(records.get(0).status()).isEqualTo(BillerResult.SUCCESS);
        assertThat(records.get(1).amount()).isEqualTo(new BigDecimal("125.50"));
    }

    @Test
    void parseSettlementFile_HeaderOnlyCsv_ReturnsEmptyList() {
        String headerOnly = "reference,biller_reference,meter_number,amount,currency,status,paid_at\n";

        assertThat(adapter.parseSettlementFile(headerOnly)).isEmpty();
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
