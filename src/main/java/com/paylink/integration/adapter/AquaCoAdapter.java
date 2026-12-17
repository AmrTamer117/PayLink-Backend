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
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Component
public class AquaCoAdapter extends AbstractHttpBillerAdapter {

    public static final String BILLER_CODE = "AQUACO";
    private static final String BILLER_LABEL = "AquaCo";
    private static final String SOAP_NS = "http://schemas.xmlsoap.org/soap/envelope/";
    private static final String AQUACO_NS = "http://aquaco.eg/ws/v1";

    public AquaCoAdapter(
            ConfigurationService configurationService,
            @Value("${paylink.billers.aquaco.base-url:http://localhost:8082}") String baseUrl
    ) {
        super(configurationService, baseUrl);
    }

    @Override
    public String billerCode() {
        return BILLER_CODE;
    }

    @Override
    public BillerInquiryResponse inquire(BillerInquiryRequest request) {
        if (request == null) {
            throw new InvalidRequestException("AquaCo inquiry request is required");
        }
        String subscriberRef = request.getInput("subscriberNumber", "subscriberRef", "subscriber_number");
        if (subscriberRef == null) {
            throw new InvalidRequestException("subscriberNumber is required for AquaCo inquiry");
        }

        String soapBody = "<aq:WaterBillInquiryRequest>"
                + "<aq:SubscriberRef>" + xmlEscape(subscriberRef) + "</aq:SubscriberRef>"
                + "</aq:WaterBillInquiryRequest>";
        try {
            HttpResponse<String> response = postSoap(soapBody);
            String rawXml = response.body() != null ? response.body() : "";
            String sanitized = SensitiveDataMasker.mask(rawXml);
            Document doc = parseXmlDocument(rawXml);

            if (hasElement(doc, "Fault")) {
                String errorCode = extractText(doc, "ErrorCode", "AQ_ERR_UNKNOWN");
                if ("AQ_ERR_SUBSCRIBER_NOT_FOUND".equals(errorCode)) {
                    throw new ResourceNotFoundException("Water subscriber account was not found: " + subscriberRef);
                }
                throw new BillerIntegrationException(normalizeErrorReason(errorCode));
            }

            BigDecimal dueAmount = parseMoney(extractText(doc, "DueAmount", "0.00"));
            return new BillerInquiryResponse(
                    BILLER_CODE,
                    extractText(doc, "SubscriberRef", subscriberRef),
                    extractText(doc, "AccountHolder", ""),
                    dueAmount,
                    extractText(doc, "CurrencyCode", "EGP"),
                    extractText(doc, "BillingCycle", ""),
                    extractText(doc, "BillState", "OPEN"),
                    sanitized
            );
        } catch (HttpTimeoutException ex) {
            log.warn("AquaCo inquiry timed out for subscriber={}", subscriberRef);
            throw BillerIntegrationException.timeout("AquaCo bill inquiry timed out");
        } catch (IOException ex) {
            throw new BillerIntegrationException(
                    "Failed to communicate with AquaCo: " + SensitiveDataMasker.mask(ex.getMessage())
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BillerIntegrationException("AquaCo bill inquiry was interrupted");
        }
    }

    @Override
    public BillerPaymentResponse pay(BillerPaymentRequest request) {
        validateCommonPaymentFields(request, BILLER_LABEL);
        String subscriberRef = request.getInput("subscriberNumber", "subscriberRef", "subscriber_number");
        if (subscriberRef == null) {
            throw new InvalidRequestException("subscriberNumber is required for AquaCo payment");
        }

        String soapBody = "<aq:WaterBillPaymentRequest>"
                + "<aq:ExternalTxnId>" + xmlEscape(request.paymentReference()) + "</aq:ExternalTxnId>"
                + "<aq:SubscriberRef>" + xmlEscape(subscriberRef) + "</aq:SubscriberRef>"
                + "<aq:PaidAmount>" + xmlEscape(formatMoney(request.amount())) + "</aq:PaidAmount>"
                + "</aq:WaterBillPaymentRequest>";

        return executeSoapPaymentOperation(request.paymentReference(), soapBody);
    }

    @Override
    public BillerPaymentResponse queryStatus(String paymentReference) {
        if (paymentReference == null || paymentReference.isBlank()) {
            throw new InvalidRequestException("paymentReference is required");
        }
        String soapBody = "<aq:WaterPaymentStatusRequest>"
                + "<aq:ExternalTxnId>" + xmlEscape(paymentReference) + "</aq:ExternalTxnId>"
                + "</aq:WaterPaymentStatusRequest>";
        return executeSoapPaymentOperation(paymentReference, soapBody);
    }

    @Override
    public List<SettlementRecord> parseSettlementFile(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            return List.of();
        }
        Document doc = parseXmlDocument(rawContent);
        Element root = doc.getDocumentElement();
        String rootName = (root != null) ? root.getLocalName() : null;
        NodeList nodes = doc.getElementsByTagNameNS("*", "Transaction");
        if (!"AquaCoSettlementReport".equals(rootName) && nodes.getLength() == 0) {
            throw new InvalidRequestException("Invalid AquaCo XML settlement report structure");
        }
        List<SettlementRecord> records = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element tx = (Element) nodes.item(i);
            String paymentRef = extractChildText(tx, "ExternalTxnId", "");
            if (paymentRef.isBlank()) {
                throw new InvalidRequestException("Missing ExternalTxnId in AquaCo XML settlement record");
            }
            String rawAmount = extractChildText(tx, "PaidAmount", "");
            if (rawAmount.isBlank()) {
                throw new InvalidRequestException("Missing PaidAmount in AquaCo XML settlement record");
            }
            BigDecimal amount;
            try {
                amount = parseMoney(rawAmount);
            } catch (NumberFormatException ex) {
                throw new InvalidRequestException("Invalid PaidAmount in AquaCo XML settlement record: " + rawAmount);
            }
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                throw new InvalidRequestException("Settlement PaidAmount must be positive: " + rawAmount);
            }
            String outcome = extractChildText(tx, "PaymentOutcome", "");
            BillerResult status = "CONFIRMED".equalsIgnoreCase(outcome)
                    ? BillerResult.SUCCESS
                    : BillerResult.FAILED;
            records.add(new SettlementRecord(
                    BILLER_CODE,
                    paymentRef,
                    extractChildText(tx, "AquaReceiptNo", ""),
                    amount,
                    extractChildText(tx, "CurrencyCode", "EGP"),
                    status,
                    parseInstantOrNow(extractChildText(tx, "ConfirmedAt", ""))
            ));
        }
        return List.copyOf(records);
    }

    private BillerPaymentResponse executeSoapPaymentOperation(String paymentReference, String soapBody) {
        try {
            HttpResponse<String> response = postSoap(soapBody);
            String rawXml = response.body() != null ? response.body() : "";
            String sanitized = SensitiveDataMasker.mask(rawXml);
            Document doc;
            try {
                doc = parseXmlDocument(rawXml);
            } catch (BillerIntegrationException ex) {
                log.warn("AquaCo returned malformed XML for ref={} (HTTP {})",
                        paymentReference, response.statusCode());
                return new BillerPaymentResponse(
                        BILLER_CODE,
                        paymentReference,
                        null,
                        BillerResult.FAILED,
                        "Water biller returned an unreadable response; please try again later",
                        "AQ_ERR_MALFORMED_RESPONSE",
                        sanitized,
                        Instant.now()
                );
            }

            if (hasElement(doc, "Fault") || response.statusCode() < 200 || response.statusCode() >= 300) {
                String errorCode = extractText(doc, "ErrorCode", "HTTP_" + response.statusCode());
                return new BillerPaymentResponse(
                        BILLER_CODE,
                        paymentReference,
                        null,
                        BillerResult.FAILED,
                        normalizeErrorReason(errorCode),
                        errorCode,
                        sanitized,
                        Instant.now()
                );
            }

            String outcome = extractText(doc, "PaymentOutcome", "");
            String receiptNo = extractText(doc, "AquaReceiptNo", null);
            Instant confirmedAt = parseInstantOrNow(extractText(doc, "ConfirmedAt", ""));
            if ("CONFIRMED".equalsIgnoreCase(outcome)) {
                return new BillerPaymentResponse(
                        BILLER_CODE, paymentReference, receiptNo, BillerResult.SUCCESS,
                        null, null, sanitized, confirmedAt
                );
            }

            return new BillerPaymentResponse(
                    BILLER_CODE, paymentReference, receiptNo, BillerResult.FAILED,
                    "AquaCo did not confirm the water bill payment",
                    "AQ_ERR_UNCONFIRMED", sanitized, confirmedAt
            );
        } catch (HttpTimeoutException ex) {
            log.warn("AquaCo SOAP request timed out for ref={}", paymentReference);
            return timeoutResponse(paymentReference, BILLER_LABEL);
        } catch (IOException ex) {
            log.warn("AquaCo SOAP network error for ref={}: {}",
                    paymentReference, SensitiveDataMasker.mask(ex.getMessage()));
            return timeoutResponse(paymentReference, BILLER_LABEL);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return timeoutResponse(paymentReference, BILLER_LABEL);
        }
    }

    private HttpResponse<String> postSoap(String bodyXml) throws IOException, InterruptedException {
        String envelope = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<soap:Envelope xmlns:soap=\"" + SOAP_NS + "\" xmlns:aq=\"" + AQUACO_NS + "\">"
                + "<soap:Body>" + bodyXml + "</soap:Body>"
                + "</soap:Envelope>";
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/aquaco/ws"))
                .timeout(resolveTimeout())
                .header("Content-Type", "text/xml; charset=utf-8")
                .header("Accept", "text/xml")
                .POST(HttpRequest.BodyPublishers.ofString(envelope, StandardCharsets.UTF_8))
                .build();
        return httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
    }

    private Document parseXmlDocument(String xml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(new InputSource(new StringReader(xml)));
        } catch (Exception ex) {
            throw new BillerIntegrationException("Failed to parse AquaCo XML response");
        }
    }

    private boolean hasElement(Document doc, String localName) {
        return doc.getElementsByTagNameNS("*", localName).getLength() > 0;
    }

    private String extractText(Document doc, String localName, String fallback) {
        NodeList nodes = doc.getElementsByTagNameNS("*", localName);
        if (nodes.getLength() == 0) {
            return fallback;
        }
        String text = nodes.item(0).getTextContent();
        return (text == null || text.isBlank()) ? fallback : text.trim();
    }

    private String extractChildText(Element parent, String localName, String fallback) {
        NodeList nodes = parent.getElementsByTagNameNS("*", localName);
        if (nodes.getLength() == 0) {
            return fallback;
        }
        String text = nodes.item(0).getTextContent();
        return (text == null || text.isBlank()) ? fallback : text.trim();
    }

    private String normalizeErrorReason(String errorCode) {
        return switch (errorCode) {
            case "AQ_ERR_OVERPAYMENT_REJECTED" -> "Payment amount exceeds the billed water amount due";
            case "AQ_ERR_SUBSCRIBER_NOT_FOUND" -> "Water subscriber account number was not found";
            case "AQ_ERR_TXN_NOT_FOUND" -> "Water payment transaction was not found at AquaCo";
            case "AQ_ERR_INVALID_REQUEST" -> "Invalid water bill payment details submitted";
            case "AQ_ERR_MALFORMED_XML", "AQ_ERR_UNSUPPORTED_OPERATION" ->
                    "Water biller could not process the payment request format";
            case "AQ_ERR_INTERNAL" -> "AquaCo service is temporarily unable to process the payment";
            default -> "AquaCo declined the water bill payment";
        };
    }

    private String xmlEscape(String value) {
        return value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
