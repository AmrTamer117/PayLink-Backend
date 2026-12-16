package com.paylink.integration.adapter;

import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.BillerResult;
import com.paylink.common.service.ConfigurationService;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.dto.SettlementRecord;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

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
class AquaCoAdapterTest {

    @Mock
    private ConfigurationService configurationService;

    private HttpServer server;
    private AquaCoAdapter adapter;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        lenient().when(configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS)).thenReturn(5);
        adapter = new AquaCoAdapter(configurationService, baseUrl);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void inquire_ValidSoapSubscriber_ParsesXmlResponseWithExactAmount() {
        server.createContext("/aquaco/ws", exchange -> {
            String reqXml = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(reqXml).contains("WaterBillInquiryRequest");
            assertThat(reqXml).contains("<aq:SubscriberRef>WTR-100001</aq:SubscriberRef>");

            String xml = """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" xmlns:aq="http://aquaco.eg/ws/v1">
                      <soap:Body>
                        <aq:WaterBillInquiryResponse>
                          <aq:SubscriberRef>WTR-100001</aq:SubscriberRef>
                          <aq:AccountHolder>Hassan Ibrahim (Mock)</aq:AccountHolder>
                          <aq:DueAmount>200.00</aq:DueAmount>
                          <aq:CurrencyCode>EGP</aq:CurrencyCode>
                          <aq:BillingCycle>2026-12</aq:BillingCycle>
                          <aq:BillState>OPEN</aq:BillState>
                        </aq:WaterBillInquiryResponse>
                      </soap:Body>
                    </soap:Envelope>
                    """;
            sendXml(exchange, 200, xml);
        });

        BillerInquiryResponse response = adapter.inquire(
                new BillerInquiryRequest("AQUACO", Map.of("subscriberNumber", "WTR-100001"))
        );

        assertThat(response.billerCode()).isEqualTo("AQUACO");
        assertThat(response.accountIdentifier()).isEqualTo("WTR-100001");
        assertThat(response.customerName()).isEqualTo("Hassan Ibrahim (Mock)");
        assertThat(response.amountDue()).isEqualTo(new BigDecimal("200.00"));
        assertThat(response.currency()).isEqualTo("EGP");
        assertThat(response.billingPeriod()).isEqualTo("2026-12");
        assertThat(response.status()).isEqualTo("OPEN");
    }

    @Test
    void pay_ValidWaterPayment_ParsesSoapSuccessAndReceiptNumber() {
        server.createContext("/aquaco/ws", exchange -> {
            String reqXml = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(reqXml).contains("WaterBillPaymentRequest");
            assertThat(reqXml).contains("<aq:ExternalTxnId>PAY-AQ-001</aq:ExternalTxnId>");
            assertThat(reqXml).contains("<aq:PaidAmount>200.00</aq:PaidAmount>");

            String xml = """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" xmlns:aq="http://aquaco.eg/ws/v1">
                      <soap:Body>
                        <aq:WaterBillPaymentResponse>
                          <aq:ExternalTxnId>PAY-AQ-001</aq:ExternalTxnId>
                          <aq:AquaReceiptNo>AQC-000001</aq:AquaReceiptNo>
                          <aq:SubscriberRef>WTR-100001</aq:SubscriberRef>
                          <aq:PaidAmount>200.00</aq:PaidAmount>
                          <aq:CurrencyCode>EGP</aq:CurrencyCode>
                          <aq:PaymentOutcome>CONFIRMED</aq:PaymentOutcome>
                          <aq:ConfirmedAt>2026-12-16T18:10:00Z</aq:ConfirmedAt>
                          <aq:SettlementDate>2026-12-16</aq:SettlementDate>
                        </aq:WaterBillPaymentResponse>
                      </soap:Body>
                    </soap:Envelope>
                    """;
            sendXml(exchange, 200, xml);
        });

        BillerPaymentResponse response = adapter.pay(new BillerPaymentRequest(
                "AQUACO", "PAY-AQ-001", new BigDecimal("200.00"), "EGP", Map.of("subscriberNumber", "WTR-100001")
        ));

        assertThat(response.result()).isEqualTo(BillerResult.SUCCESS);
        assertThat(response.billerReference()).isEqualTo("AQC-000001");
        assertThat(response.failureReason()).isNull();
    }

    @Test
    void pay_OverpaymentSoapFault422_NormalizesErrorCodePerOq35AndMasksSecretsPerOq40() {
        server.createContext("/aquaco/ws", exchange -> {
            String faultXml = """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" xmlns:aq="http://aquaco.eg/ws/v1">
                      <soap:Body>
                        <soap:Fault>
                          <faultcode>soap:Client</faultcode>
                          <faultstring>Payment amount 250.00 EGP exceeds billed amount 200.00 EGP</faultstring>
                          <detail>
                            <aq:AquaCoFault>
                              <aq:ErrorCode>AQ_ERR_OVERPAYMENT_REJECTED</aq:ErrorCode>
                              <aq:ErrorMessage>Payment amount exceeds billed amount</aq:ErrorMessage>
                              <aq:AuthToken>super-secret-soap-token-999</aq:AuthToken>
                            </aq:AquaCoFault>
                          </detail>
                        </soap:Fault>
                      </soap:Body>
                    </soap:Envelope>
                    """;
            sendXml(exchange, 422, faultXml);
        });

        BillerPaymentResponse response = adapter.pay(new BillerPaymentRequest(
                "AQUACO", "PAY-AQ-OVER", new BigDecimal("250.00"), "EGP", Map.of("subscriberNumber", "WTR-100001")
        ));

        assertThat(response.result()).isEqualTo(BillerResult.FAILED);
        assertThat(response.errorCode()).isEqualTo("AQ_ERR_OVERPAYMENT_REJECTED");
        assertThat(response.failureReason()).containsIgnoringCase("exceeds");
        assertThat(response.sanitizedRawResponse())
                .doesNotContain("super-secret-soap-token-999")
                .contains("***MASKED***");
    }

    @Test
    void pay_SlowSoapServerExceedingTimeout_ReturnsBillerResultTimeout() {
        when(configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS)).thenReturn(1);
        server.createContext("/aquaco/ws", exchange -> {
            try {
                Thread.sleep(2200L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            sendXml(exchange, 200, "<soap:Envelope/>");
        });

        BillerPaymentResponse response = adapter.pay(new BillerPaymentRequest(
                "AQUACO", "PAY-AQ-SLOW", new BigDecimal("200.00"), "EGP", Map.of("subscriberNumber", "WTR-100001")
        ));

        assertThat(response.result()).isEqualTo(BillerResult.TIMEOUT);
        assertThat(response.errorCode()).isEqualTo("BILLER_TIMEOUT");
    }

    @Test
    void queryStatus_ConfirmedTransaction_ReturnsSuccess() {
        server.createContext("/aquaco/ws", exchange -> {
            String xml = """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" xmlns:aq="http://aquaco.eg/ws/v1">
                      <soap:Body>
                        <aq:WaterPaymentStatusResponse>
                          <aq:ExternalTxnId>PAY-AQ-001</aq:ExternalTxnId>
                          <aq:AquaReceiptNo>AQC-000001</aq:AquaReceiptNo>
                          <aq:SubscriberRef>WTR-100001</aq:SubscriberRef>
                          <aq:PaidAmount>200.00</aq:PaidAmount>
                          <aq:CurrencyCode>EGP</aq:CurrencyCode>
                          <aq:PaymentOutcome>CONFIRMED</aq:PaymentOutcome>
                          <aq:ConfirmedAt>2026-12-16T18:10:00Z</aq:ConfirmedAt>
                          <aq:SettlementDate>2026-12-16</aq:SettlementDate>
                        </aq:WaterPaymentStatusResponse>
                      </soap:Body>
                    </soap:Envelope>
                    """;
            sendXml(exchange, 200, xml);
        });

        BillerPaymentResponse response = adapter.queryStatus("PAY-AQ-001");

        assertThat(response.result()).isEqualTo(BillerResult.SUCCESS);
        assertThat(response.billerReference()).isEqualTo("AQC-000001");
    }

    @Test
    void parseSettlementFile_AquaCoXmlReport_ParsesAllTransactions() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <AquaCoSettlementReport businessDate="2026-12-16" currency="EGP" recordCount="1">
                  <Transactions>
                    <Transaction>
                      <ExternalTxnId>PAY-AQ-001</ExternalTxnId>
                      <AquaReceiptNo>AQC-000001</AquaReceiptNo>
                      <SubscriberRef>WTR-100001</SubscriberRef>
                      <PaidAmount>200.00</PaidAmount>
                      <CurrencyCode>EGP</CurrencyCode>
                      <PaymentOutcome>CONFIRMED</PaymentOutcome>
                      <ConfirmedAt>2026-12-16T18:10:00Z</ConfirmedAt>
                    </Transaction>
                  </Transactions>
                </AquaCoSettlementReport>
                """;

        List<SettlementRecord> records = adapter.parseSettlementFile(xml);

        assertThat(records).hasSize(1);
        assertThat(records.get(0).billerCode()).isEqualTo("AQUACO");
        assertThat(records.get(0).paymentReference()).isEqualTo("PAY-AQ-001");
        assertThat(records.get(0).billerReference()).isEqualTo("AQC-000001");
        assertThat(records.get(0).amount()).isEqualTo(new BigDecimal("200.00"));
        assertThat(records.get(0).status()).isEqualTo(BillerResult.SUCCESS);
    }

    @Test
    void inquire_UnknownSubscriberFault_ThrowsResourceNotFoundException() {
        server.createContext("/aquaco/ws", exchange -> {
            String faultXml = """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" xmlns:aq="http://aquaco.eg/ws/v1">
                      <soap:Body>
                        <soap:Fault>
                          <faultcode>soap:Client</faultcode>
                          <faultstring>Unknown AquaCo subscriber</faultstring>
                          <detail>
                            <aq:AquaCoFault>
                              <aq:ErrorCode>AQ_ERR_SUBSCRIBER_NOT_FOUND</aq:ErrorCode>
                            </aq:AquaCoFault>
                          </detail>
                        </soap:Fault>
                      </soap:Body>
                    </soap:Envelope>
                    """;
            sendXml(exchange, 404, faultXml);
        });

        assertThatThrownBy(() -> adapter.inquire(
                new BillerInquiryRequest("AQUACO", Map.of("subscriberNumber", "WTR-MISSING"))
        )).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void queryStatus_UnknownTransactionFault_ReturnsFailedWithNormalizedReason() {
        server.createContext("/aquaco/ws", exchange -> {
            String faultXml = """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" xmlns:aq="http://aquaco.eg/ws/v1">
                      <soap:Body>
                        <soap:Fault>
                          <detail>
                            <aq:AquaCoFault>
                              <aq:ErrorCode>AQ_ERR_TXN_NOT_FOUND</aq:ErrorCode>
                            </aq:AquaCoFault>
                          </detail>
                        </soap:Fault>
                      </soap:Body>
                    </soap:Envelope>
                    """;
            sendXml(exchange, 404, faultXml);
        });

        BillerPaymentResponse response = adapter.queryStatus("PAY-AQ-UNKNOWN");

        assertThat(response.result()).isEqualTo(BillerResult.FAILED);
        assertThat(response.errorCode()).isEqualTo("AQ_ERR_TXN_NOT_FOUND");
        assertThat(response.failureReason()).containsIgnoringCase("not found");
    }

    private void sendXml(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/xml; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
