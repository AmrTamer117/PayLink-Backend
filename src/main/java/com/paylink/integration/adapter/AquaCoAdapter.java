package com.paylink.integration.adapter;

import com.paylink.common.model.BillerResult;
import com.paylink.biller.model.ProcessingMode;
import com.paylink.integration.config.BillerIntegrationSettings;
import com.paylink.integration.dto.BillerResponse;
import com.paylink.integration.dto.BillerSubmission;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.util.Map;

@Component
public class AquaCoAdapter implements BillerAdapter {

    private final BillerHttpClient httpClient;

    public AquaCoAdapter(BillerHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public String billerCode() {
        return "AQUACO";
    }

    @Override
    public ProcessingMode processingMode() {
        return ProcessingMode.SYNC;
    }

    @Override
    public BillerResponse submit(
            BillerSubmission submission,
            BillerIntegrationSettings.AdapterSettings settings) {
        BillerHttpClient.HttpExchange exchange =
                httpClient.post(settings, "application/soap+xml; charset=utf-8",
                        requestXml(submission));
        if (exchange.timedOut()) {
            return BillerResponse.timeout("UPSTREAM_TIMEOUT",
                    "Biller did not return a definitive response");
        }
        if (exchange.body() == null) {
            return BillerResponse.timeout("INVALID_UPSTREAM_RESPONSE",
                    "Biller returned an oversized or empty response");
        }

        try {
            Document document = parseXml(exchange.body());
            String faultCode = elementText(document, "faultcode", "Value");
            String faultMessage = elementText(document, "faultstring", "Text");
            if (faultCode != null) {
                if (isServerFault(faultCode)) {
                    return BillerResponse.timeout("UPSTREAM_UNAVAILABLE",
                            "Biller service is temporarily unavailable");
                }
                String code = CredentialMasker.mask(
                        safeCode(faultCode), settings.apiKey());
                String message = CredentialMasker.mask(faultMessage, settings.apiKey());
                return new BillerResponse(BillerResult.FAILED, null, null, code,
                        message == null ? "Biller returned a SOAP fault" : message);
            }
            if (exchange.statusCode() >= 500) {
                return BillerResponse.timeout("UPSTREAM_UNAVAILABLE",
                        "Biller service is temporarily unavailable");
            }
            if (exchange.statusCode() >= 400) {
                return new BillerResponse(BillerResult.FAILED, null, null,
                        "SOAP_HTTP_ERROR", "Biller rejected the request");
            }

            String status = elementText(document, "status", "Status");
            String reference = elementText(document, "billerReference", "Reference");
            String message = CredentialMasker.mask(
                    elementText(document, "message", "Message"), settings.apiKey());
            String code = elementText(document, "code", "Code");
            return switch (normalizeStatus(status)) {
                case ACCEPTED -> new BillerResponse(BillerResult.ACCEPTED, reference, null,
                        safeCode(code), fallback(message, "Biller accepted the request"));
                case SUCCESS -> new BillerResponse(BillerResult.SUCCESS, reference, null,
                        null, fallback(message, "Biller completed the payment"));
                case FAILED -> new BillerResponse(BillerResult.FAILED, reference, null,
                        safeCode(code), fallback(message, "Biller rejected the payment"));
                case TIMEOUT -> BillerResponse.timeout("INVALID_UPSTREAM_STATUS",
                        "Biller returned an unrecognized payment status");
            };
        } catch (ParserConfigurationException | SAXException | IOException exception) {
            return BillerResponse.timeout("INVALID_UPSTREAM_RESPONSE",
                    "Biller returned invalid SOAP XML");
        }
    }

    private String requestXml(BillerSubmission submission) {
        StringBuilder inputXml = new StringBuilder();
        for (Map.Entry<String, Object> input : submission.customerInputs().entrySet()) {
            inputXml.append("<Input name=\"").append(escape(input.getKey())).append("\">")
                    .append(escape(String.valueOf(input.getValue()))).append("</Input>");
        }
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope">
                  <soap:Body>
                    <SubmitPayment>
                      <PaymentReference>%s</PaymentReference>
                      <Amount>%s</Amount>
                      <CustomerInputs>%s</CustomerInputs>
                    </SubmitPayment>
                  </soap:Body>
                </soap:Envelope>
                """.formatted(escape(submission.paymentReference()),
                submission.amount().toPlainString(), inputXml);
    }

    private Document parseXml(String xml)
            throws ParserConfigurationException, IOException, SAXException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
    }

    private String elementText(Document document, String... names) {
        for (String name : names) {
            NodeList nodes = document.getElementsByTagNameNS("*", name);
            if (nodes.getLength() == 0) {
                nodes = document.getElementsByTagName(name);
            }
            if (nodes.getLength() > 0) {
                Node node = nodes.item(0);
                if (node instanceof Element element) {
                    return element.getTextContent();
                }
            }
        }
        return null;
    }

    private BillerResult normalizeStatus(String status) {
        if (status == null) {
            return BillerResult.TIMEOUT;
        }
        return switch (status.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "ACCEPTED", "PENDING", "PROCESSING" -> BillerResult.ACCEPTED;
            case "SUCCESS", "COMPLETED", "PAID" -> BillerResult.SUCCESS;
            case "FAILED", "REFUSED", "REJECTED", "OVERPAYMENT_NOT_ALLOWED" ->
                    BillerResult.FAILED;
            default -> BillerResult.TIMEOUT;
        };
    }

    private String safeCode(String code) {
        return code == null || code.isBlank() ? "SOAP_FAULT" : code.substring(
                0, Math.min(code.length(), 100));
    }

    private boolean isServerFault(String faultCode) {
        return "SERVER".equalsIgnoreCase(faultCode)
                || "RECEIVER".equalsIgnoreCase(faultCode)
                || "INTERNAL_SERVER_ERROR".equalsIgnoreCase(faultCode);
    }

    private String fallback(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;");
    }
}
