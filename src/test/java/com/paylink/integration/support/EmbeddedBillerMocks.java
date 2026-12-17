package com.paylink.integration.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Self-contained, multi-threaded embedded HTTP mock servers for ElectroCo (REST/JSON),
 * AquaCo (SOAP XML), TopUpNet (Async REST/JSON), and GasCo (plug-and-play 4th biller).
 * Uses ephemeral ports (0) and interruptible {@link CountDownLatch} delays so CI runs
 * need zero external containers and shut down cleanly without hanging threads.
 */
public final class EmbeddedBillerMocks {

    private EmbeddedBillerMocks() {
    }

    public static final class ElectroCoMockServer implements AutoCloseable {

        private final HttpServer server;
        private final ExecutorService executor;
        private final AtomicLong payDelayMillis = new AtomicLong(0L);
        private final AtomicBoolean forceOutage = new AtomicBoolean(false);
        private final AtomicInteger payRequestCount = new AtomicInteger(0);
        private final AtomicReference<CountDownLatch> delayReleaseLatch =
                new AtomicReference<>(new CountDownLatch(1));

        public ElectroCoMockServer() throws IOException {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.executor = Executors.newCachedThreadPool();
            this.server.setExecutor(executor);
            this.server.createContext("/api/v2/bills/", this::handleInquiry);
            this.server.createContext("/api/v2/payments", this::handlePayment);
            this.server.start();
        }

        public String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        public void setPayDelayMillis(long millis) {
            this.payDelayMillis.set(Math.max(0L, millis));
        }

        public void setForceOutage(boolean outage) {
            this.forceOutage.set(outage);
        }

        public void reset() {
            releasePendingDelays();
            this.delayReleaseLatch.set(new CountDownLatch(1));
            this.payDelayMillis.set(0L);
            this.forceOutage.set(false);
            this.payRequestCount.set(0);
        }

        public int payRequestCount() {
            return payRequestCount.get();
        }

        private void handleInquiry(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            String meter = path.substring(path.lastIndexOf('/') + 1);
            String sig = exchange.getRequestHeaders().getFirst("X-ElectroCo-Signature");
            String ts = exchange.getRequestHeaders().getFirst("X-ElectroCo-Timestamp");
            if (sig == null || sig.isBlank() || ts == null || ts.isBlank()) {
                writeResponse(exchange, 401, "application/json",
                        "{\"error\":\"UNAUTHORIZED\",\"message\":\"Missing signature headers\"}");
                return;
            }
            String body = """
                    {
                      "meter_ref": "%s",
                      "customer_name": "Ahmed Hassan (Mock)",
                      "amount_piasters": 35000,
                      "currency": "EGP",
                      "billing_month": "2026-12",
                      "status": "UNPAID"
                    }
                    """.formatted(meter);
            writeResponse(exchange, 200, "application/json", body);
        }

        private void handlePayment(HttpExchange exchange) throws IOException {
            int seq = payRequestCount.incrementAndGet();
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String sig = exchange.getRequestHeaders().getFirst("X-ElectroCo-Signature");
            String ts = exchange.getRequestHeaders().getFirst("X-ElectroCo-Timestamp");
            if (sig == null || sig.isBlank() || ts == null || ts.isBlank()) {
                writeResponse(exchange, 401, "application/json",
                        "{\"error\":\"UNAUTHORIZED\",\"message\":\"Missing signature headers\"}");
                return;
            }

            long delay = payDelayMillis.get();
            if (delay > 0L) {
                CountDownLatch latch = delayReleaseLatch.get();
                try {
                    boolean releasedEarly = latch.await(delay, TimeUnit.MILLISECONDS);
                    if (releasedEarly) {
                        exchange.close();
                        return;
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    exchange.close();
                    return;
                }
            }

            if (forceOutage.get()) {
                writeResponse(exchange, 503, "application/json",
                        "{\"error\":\"SERVICE_UNAVAILABLE\",\"message\":\"ElectroCo outage\"}");
                return;
            }

            String ref = extractJsonString(reqBody, "tx_ref", "REF-" + seq);
            String body = """
                    {
                      "tx_ref": "%s",
                      "biller_tx_ref": "ELC-V2-%06d",
                      "status": "SUCCESS",
                      "paid_at": "%s"
                    }
                    """.formatted(ref, seq, Instant.now());
            writeResponse(exchange, 200, "application/json", body);
        }

        private void releasePendingDelays() {
            delayReleaseLatch.get().countDown();
        }

        @Override
        public void close() {
            releasePendingDelays();
            server.stop(0);
            executor.shutdownNow();
        }
    }

    public static final class AquaCoMockServer implements AutoCloseable {

        private final HttpServer server;
        private final ExecutorService executor;
        private final AtomicBoolean refusePayments = new AtomicBoolean(false);
        private final AtomicReference<String> refusalErrorCode =
                new AtomicReference<>("AQ_ERR_OVERPAYMENT_REJECTED");
        private final AtomicInteger payRequestCount = new AtomicInteger(0);

        public AquaCoMockServer() throws IOException {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.executor = Executors.newCachedThreadPool();
            this.server.setExecutor(executor);
            this.server.createContext("/aquaco/ws", this::handleSoap);
            this.server.start();
        }

        public String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        public void setRefusePayments(boolean refuse) {
            this.refusePayments.set(refuse);
        }

        public void setRefusalErrorCode(String code) {
            this.refusalErrorCode.set(code);
        }

        public void reset() {
            this.refusePayments.set(false);
            this.refusalErrorCode.set("AQ_ERR_OVERPAYMENT_REJECTED");
            this.payRequestCount.set(0);
        }

        public int payRequestCount() {
            return payRequestCount.get();
        }

        private void handleSoap(HttpExchange exchange) throws IOException {
            String xml = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

            if (xml.contains("WaterBillInquiryRequest")) {
                String subscriber = extractXmlTag(xml, "SubscriberRef", "WTR-100001");
                String body = """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
                                       xmlns:aq="http://aquaco.eg/ws/v1">
                          <soap:Body>
                            <aq:WaterBillInquiryResponse>
                              <aq:SubscriberRef>%s</aq:SubscriberRef>
                              <aq:AccountHolder>Mona Ali (Mock)</aq:AccountHolder>
                              <aq:DueAmount>200.00</aq:DueAmount>
                              <aq:CurrencyCode>EGP</aq:CurrencyCode>
                              <aq:BillingCycle>2026-12</aq:BillingCycle>
                              <aq:BillState>UNPAID</aq:BillState>
                            </aq:WaterBillInquiryResponse>
                          </soap:Body>
                        </soap:Envelope>
                        """.formatted(subscriber);
                writeResponse(exchange, 200, "text/xml; charset=utf-8", body);
                return;
            }

            if (xml.contains("WaterBillPaymentRequest")) {
                int seq = payRequestCount.incrementAndGet();
                String txnId = extractXmlTag(xml, "ExternalTxnId", "TXN-" + seq);
                String subscriber = extractXmlTag(xml, "SubscriberRef", "WTR-100001");
                String paidAmount = extractXmlTag(xml, "PaidAmount", "200.00");

                if (refusePayments.get()) {
                    String errCode = refusalErrorCode.get();
                    String faultXml = """
                            <?xml version="1.0" encoding="UTF-8"?>
                            <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
                                           xmlns:aq="http://aquaco.eg/ws/v1">
                              <soap:Body>
                                <soap:Fault>
                                  <faultcode>soap:Client</faultcode>
                                  <faultstring>Overpayment rejected by AquaCo billing engine</faultstring>
                                  <detail>
                                    <aq:AquaCoFault>
                                      <aq:ErrorCode>%s</aq:ErrorCode>
                                      <aq:ErrorMessage>PaidAmount exceeds DueAmount</aq:ErrorMessage>
                                    </aq:AquaCoFault>
                                  </detail>
                                </soap:Fault>
                              </soap:Body>
                            </soap:Envelope>
                            """.formatted(errCode);
                    writeResponse(exchange, 422, "text/xml; charset=utf-8", faultXml);
                    return;
                }

                String okXml = """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
                                       xmlns:aq="http://aquaco.eg/ws/v1">
                          <soap:Body>
                            <aq:WaterBillPaymentResponse>
                              <aq:ExternalTxnId>%s</aq:ExternalTxnId>
                              <aq:AquaReceiptNo>AQC-%06d</aq:AquaReceiptNo>
                              <aq:SubscriberRef>%s</aq:SubscriberRef>
                              <aq:PaidAmount>%s</aq:PaidAmount>
                              <aq:CurrencyCode>EGP</aq:CurrencyCode>
                              <aq:PaymentOutcome>CONFIRMED</aq:PaymentOutcome>
                              <aq:ConfirmedAt>%s</aq:ConfirmedAt>
                            </aq:WaterBillPaymentResponse>
                          </soap:Body>
                        </soap:Envelope>
                        """.formatted(txnId, seq, subscriber, paidAmount, Instant.now());
                writeResponse(exchange, 200, "text/xml; charset=utf-8", okXml);
                return;
            }

            writeResponse(exchange, 400, "text/xml; charset=utf-8",
                    "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                            + "<soap:Body><soap:Fault><faultcode>soap:Client</faultcode></soap:Fault>"
                            + "</soap:Body></soap:Envelope>");
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    public static final class TopUpNetMockServer implements AutoCloseable {

        private final HttpServer server;
        private final ExecutorService executor;
        private final AtomicInteger payRequestCount = new AtomicInteger(0);

        public TopUpNetMockServer() throws IOException {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.executor = Executors.newCachedThreadPool();
            this.server.setExecutor(executor);
            this.server.createContext("/api/v1/topups", this::handleTopUp);
            this.server.start();
        }

        public String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        public void reset() {
            this.payRequestCount.set(0);
        }

        public int payRequestCount() {
            return payRequestCount.get();
        }

        private void handleTopUp(HttpExchange exchange) throws IOException {
            int seq = payRequestCount.incrementAndGet();
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String ref = extractJsonString(reqBody, "reference", "REF-" + seq);
            String body = """
                    {
                      "status": "accepted",
                      "reference": "%s",
                      "billerReference": "TUN-ACK-%06d"
                    }
                    """.formatted(ref, seq);
            writeResponse(exchange, 202, "application/json", body);
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    public static final class GasCoMockServer implements AutoCloseable {

        private final HttpServer server;
        private final ExecutorService executor;
        private final AtomicInteger payRequestCount = new AtomicInteger(0);

        public GasCoMockServer() throws IOException {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.executor = Executors.newCachedThreadPool();
            this.server.setExecutor(executor);
            this.server.createContext("/api/gas/bills/", this::handleInquiry);
            this.server.createContext("/api/gas/pay", this::handlePay);
            this.server.start();
        }

        public String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        public int payRequestCount() {
            return payRequestCount.get();
        }

        private void handleInquiry(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            String contract = path.substring(path.lastIndexOf('/') + 1);
            String body = """
                    {
                      "contractNumber": "%s",
                      "subscriberName": "Nadia Samir (GasCo Mock)",
                      "dueAmount": "120.00",
                      "currency": "EGP",
                      "billingMonth": "2026-12"
                    }
                    """.formatted(contract);
            writeResponse(exchange, 200, "application/json", body);
        }

        private void handlePay(HttpExchange exchange) throws IOException {
            int seq = payRequestCount.incrementAndGet();
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String ref = extractJsonString(reqBody, "paymentRef", "REF-" + seq);
            String body = """
                    {
                      "paymentRef": "%s",
                      "gasReceipt": "GAS-%06d",
                      "outcome": "PAID",
                      "confirmedAt": "%s"
                    }
                    """.formatted(ref, seq, Instant.now());
            writeResponse(exchange, 200, "application/json", body);
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    private static void writeResponse(
            HttpExchange exchange, int status, String contentType, String body
    ) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        try {
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        } catch (IOException ignored) {
            // Client already closed connection (expected when client aborts at 10s timeout)
        } finally {
            exchange.close();
        }
    }

    private static String extractJsonString(String json, String field, String fallback) {
        String marker = "\"" + field + "\"";
        int idx = json.indexOf(marker);
        if (idx < 0) {
            return fallback;
        }
        int colon = json.indexOf(':', idx + marker.length());
        if (colon < 0) {
            return fallback;
        }
        int openQuote = json.indexOf('"', colon + 1);
        if (openQuote < 0) {
            return fallback;
        }
        int closeQuote = json.indexOf('"', openQuote + 1);
        if (closeQuote < 0) {
            return fallback;
        }
        return json.substring(openQuote + 1, closeQuote);
    }

    private static String extractXmlTag(String xml, String tagName, String fallback) {
        int closeTag = xml.indexOf(tagName + ">");
        if (closeTag < 0) {
            return fallback;
        }
        int start = closeTag + tagName.length() + 1;
        int end = xml.indexOf('<', start);
        if (end < 0) {
            return fallback;
        }
        return xml.substring(start, end).trim();
    }
}