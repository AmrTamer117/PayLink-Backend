package com.paylink.integration.adapter;

import com.paylink.common.exception.InvalidRequestException;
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
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TopUpNetAdapterTest {

    @Mock
    private ConfigurationService configurationService;

    private HttpServer server;
    private TopUpNetAdapter adapter;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        lenient().when(configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS)).thenReturn(5);
        adapter = new TopUpNetAdapter(configurationService, new ObjectMapper(), baseUrl);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void inquire_ValidEgyptianMobile_ReturnsAvailableOpenAmountQuote() {
        BillerInquiryResponse response = adapter.inquire(
                new BillerInquiryRequest("TOPUPNET", Map.of("mobileNumber", "01012345678"))
        );

        assertThat(response.billerCode()).isEqualTo("TOPUPNET");
        assertThat(response.accountIdentifier()).isEqualTo("01012345678");
        assertThat(response.amountDue()).isNull();
        assertThat(response.currency()).isEqualTo("EGP");
        assertThat(response.status()).isEqualTo("AVAILABLE");
    }

    @Test
    void inquire_InvalidMobileNumber_ThrowsInvalidRequestException() {
        assertThatThrownBy(() -> adapter.inquire(
                new BillerInquiryRequest("TOPUPNET", Map.of("mobileNumber", "01999999999"))
        )).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void pay_Async202Accepted_ReturnsBillerResultAcceptedAndNeverSuccess() {
        server.createContext("/api/v1/topups", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(reqBody).contains("\"reference\":\"PAY-TUN-001\"");
            assertThat(reqBody).contains("\"mobileNumber\":\"01012345678\"");
            assertThat(reqBody).contains("\"amount\":\"50.00\"");

            sendJson(exchange, 202, "{\"status\":\"accepted\",\"reference\":\"PAY-TUN-001\"}");
        });

        BillerPaymentResponse response = adapter.pay(new BillerPaymentRequest(
                "TOPUPNET", "PAY-TUN-001", new BigDecimal("50.00"), "EGP", Map.of("mobileNumber", "01012345678")
        ));

        assertThat(response.result()).isEqualTo(BillerResult.ACCEPTED);
        assertThat(response.result()).isNotEqualTo(BillerResult.SUCCESS);
        assertThat(response.paymentReference()).isEqualTo("PAY-TUN-001");
        assertThat(response.failureReason()).isNull();
    }

    @Test
    void pay_Http400And503Errors_ReturnNormalizedFailedAndMaskSecrets() {
        server.createContext("/api/v1/topups", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("PAY-TUN-503")) {
                sendJson(exchange, 503,
                        "{\"error\":\"SERVICE_UNAVAILABLE\",\"token\":\"topup-secret-token\"}");
            } else {
                sendJson(exchange, 400,
                        "{\"error\":\"INVALID_REQUEST\",\"message\":\"mobileNumber must be valid\"}");
            }
        });

        BillerPaymentResponse badReq = adapter.pay(new BillerPaymentRequest(
                "TOPUPNET", "PAY-TUN-BAD", new BigDecimal("50.00"), "EGP", Map.of("mobileNumber", "01012345678")
        ));
        BillerPaymentResponse outage = adapter.pay(new BillerPaymentRequest(
                "TOPUPNET", "PAY-TUN-503", new BigDecimal("50.00"), "EGP", Map.of("mobileNumber", "01012345678")
        ));

        assertThat(badReq.result()).isEqualTo(BillerResult.FAILED);
        assertThat(badReq.errorCode()).isEqualTo("INVALID_REQUEST");
        assertThat(outage.result()).isEqualTo(BillerResult.FAILED);
        assertThat(outage.errorCode()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(outage.sanitizedRawResponse()).doesNotContain("topup-secret-token").contains("***MASKED***");
    }

    @Test
    void pay_Timeout_ReturnsBillerResultTimeoutCleanly() {
        when(configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS)).thenReturn(1);
        server.createContext("/api/v1/topups", exchange -> {
            try {
                Thread.sleep(2200L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            sendJson(exchange, 202, "{\"status\":\"accepted\"}");
        });

        BillerPaymentResponse response = adapter.pay(new BillerPaymentRequest(
                "TOPUPNET", "PAY-TUN-SLOW", new BigDecimal("50.00"), "EGP", Map.of("mobileNumber", "01012345678")
        ));

        assertThat(response.result()).isEqualTo(BillerResult.TIMEOUT);
        assertThat(response.errorCode()).isEqualTo("BILLER_TIMEOUT");
    }

    @Test
    void queryStatus_AsyncBiller_ReturnsAcceptedNeverPrematureCompletion() {
        BillerPaymentResponse response = adapter.queryStatus("PAY-TUN-001");

        assertThat(response.result()).isEqualTo(BillerResult.ACCEPTED);
        assertThat(response.result()).isNotEqualTo(BillerResult.SUCCESS);
        assertThat(response.paymentReference()).isEqualTo("PAY-TUN-001");
    }

    @Test
    void parseSettlementFile_TopUpNetJsonReport_ParsesSuccessAndFailedRecords() {
        String json = """
                {
                  "billerCode": "TOPUPNET",
                  "businessDate": "2026-12-16",
                  "currency": "EGP",
                  "recordCount": 2,
                  "transactions": [
                    {
                      "reference": "PAY-TUN-001",
                      "billerReference": "TUN-000001",
                      "eventId": "TUN-EVT-000001",
                      "mobileNumber": "01012345678",
                      "amount": "50.00",
                      "currency": "EGP",
                      "status": "success",
                      "callbackTimestamp": "2026-12-16T18:15:00Z"
                    },
                    {
                      "reference": "PAY-TUN-002",
                      "billerReference": "TUN-000002",
                      "eventId": "TUN-EVT-000002",
                      "mobileNumber": "01112345678",
                      "amount": "25.00",
                      "currency": "EGP",
                      "status": "failed",
                      "callbackTimestamp": "2026-12-16T18:16:00Z"
                    }
                  ]
                }
                """;

        List<SettlementRecord> records = adapter.parseSettlementFile(json);

        assertThat(records).hasSize(2);
        assertThat(records.get(0).status()).isEqualTo(BillerResult.SUCCESS);
        assertThat(records.get(0).amount()).isEqualTo(new BigDecimal("50.00"));
        assertThat(records.get(0).amount().scale()).isEqualTo(2);
        assertThat(records.get(1).status()).isEqualTo(BillerResult.FAILED);
        assertThat(records.get(1).amount()).isEqualTo(new BigDecimal("25.00"));
    }

    @Test
    void parseSettlementFile_MalformedJson_ThrowsInvalidRequestException() {
        assertThatThrownBy(() -> adapter.parseSettlementFile("{not-valid-json"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> adapter.parseSettlementFile("{\"billerCode\":\"TOPUPNET\"}"))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("transactions");
        assertThatThrownBy(() -> adapter.parseSettlementFile(
                "{\"transactions\":[{\"reference\":\"\",\"amount\":\"50.00\"}]}"
        )).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> adapter.parseSettlementFile(
                "{\"transactions\":[{\"reference\":\"PAY-1\",\"amount\":\"-10.00\"}]}"
        )).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> adapter.parseSettlementFile(
                "{\"transactions\":[{\"reference\":\"PAY-1\",\"amount\":\"not-a-number\"}]}"
        )).isInstanceOf(InvalidRequestException.class);
        assertThat(adapter.parseSettlementFile("   ")).isEmpty();
    }

    @Test
    void pay_Http200AcceptedUnknownErrorCodeAndNetworkIoError_HandleAllBranchesCleanly() {
        server.createContext("/api/v1/topups", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (body.contains("PAY-200-ACC")) {
                sendJson(exchange, 200, "{\"status\":\"accepted\",\"reference\":\"PAY-200-ACC\"}");
            } else {
                sendJson(exchange, 422, "{\"error\":\"LIMIT_EXCEEDED\"}");
            }
        });

        BillerPaymentResponse accepted200 = adapter.pay(new BillerPaymentRequest(
                "TOPUPNET", "PAY-200-ACC", new BigDecimal("25.00"), "EGP", Map.of("mobileNumber", "01012345678")
        ));
        assertThat(accepted200.result()).isEqualTo(BillerResult.ACCEPTED);
        assertThat(accepted200.result()).isNotEqualTo(BillerResult.SUCCESS);

        BillerPaymentResponse defaultErr = adapter.pay(new BillerPaymentRequest(
                "TOPUPNET", "PAY-422-UNK", new BigDecimal("25.00"), "EGP", Map.of("mobileNumber", "01012345678")
        ));
        assertThat(defaultErr.result()).isEqualTo(BillerResult.FAILED);
        assertThat(defaultErr.errorCode()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(defaultErr.failureReason()).contains("TopUpNet rejected");

        // Network IO error against stopped server -> normalized TIMEOUT
        server.stop(0);
        server = null;
        BillerPaymentResponse ioErr = adapter.pay(new BillerPaymentRequest(
                "TOPUPNET", "PAY-IO-ERR", new BigDecimal("25.00"), "EGP", Map.of("mobileNumber", "01012345678")
        ));
        assertThat(ioErr.result()).isEqualTo(BillerResult.TIMEOUT);
    }

    @Test
    void validationGuardsAndAcceptedAtTimestampFallback_WorkCleanly() {
        assertThatThrownBy(() -> adapter.inquire(null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> adapter.pay(new BillerPaymentRequest(
                "TOPUPNET", "PAY-NO-MOB", new BigDecimal("10.00"), "EGP", Map.of()
        ))).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> adapter.queryStatus("  ")).isInstanceOf(InvalidRequestException.class);

        String jsonWithAcceptedAt = """
                {
                  "transactions": [
                    {
                      "reference": "PAY-TUN-ACC",
                      "billerReference": "TUN-77",
                      "amount": "30.00",
                      "currency": "EGP",
                      "status": "success",
                      "acceptedAt": "2026-12-16T19:00:00Z"
                    }
                  ]
                }
                """;
        List<SettlementRecord> parsed = adapter.parseSettlementFile(jsonWithAcceptedAt);
        assertThat(parsed).hasSize(1);
        assertThat(parsed.get(0).settledAt().toString()).isEqualTo("2026-12-16T19:00:00Z");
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
