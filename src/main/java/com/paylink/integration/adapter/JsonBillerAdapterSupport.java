package com.paylink.integration.adapter;

import com.paylink.common.model.BillerResult;
import com.paylink.integration.config.BillerIntegrationSettings;
import com.paylink.integration.dto.BillerResponse;
import com.paylink.integration.dto.BillerSubmission;
import org.springframework.boot.json.BasicJsonParser;
import org.springframework.boot.json.JsonParseException;
import org.springframework.boot.json.JsonWriter;

import java.util.LinkedHashMap;
import java.util.Map;

abstract class JsonBillerAdapterSupport implements BillerAdapter {

    private final BillerHttpClient httpClient;
    private final BasicJsonParser jsonParser = new BasicJsonParser();

    protected JsonBillerAdapterSupport(BillerHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    protected BillerResponse submitJson(
            BillerSubmission submission,
            BillerIntegrationSettings.AdapterSettings settings) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("paymentReference", submission.paymentReference());
        request.put("amount", submission.amount());
        request.put("customerInputs", submission.customerInputs());
        String requestBody = JsonWriter.<Map<String, Object>>standard().writeToString(request);

        BillerHttpClient.HttpExchange exchange =
                httpClient.post(settings, "application/json", requestBody);
        if (exchange.timedOut()) {
            return BillerResponse.timeout("UPSTREAM_TIMEOUT",
                    "Biller did not respond before the request deadline");
        }
        if (exchange.statusCode() >= 500 || exchange.statusCode() == 0) {
            return BillerResponse.timeout("UPSTREAM_UNAVAILABLE",
                    "Biller service is temporarily unavailable");
        }
        if (exchange.statusCode() >= 400 && exchange.statusCode() < 500) {
            return new BillerResponse(BillerResult.FAILED, null, null, "BILLER_REJECTED",
                    "Biller rejected the request");
        }
        if (exchange.body() == null) {
            return exchange.statusCode() == 202
                    ? new BillerResponse(BillerResult.ACCEPTED, null, null, null,
                    "Biller accepted the request")
                    : BillerResponse.timeout("INVALID_UPSTREAM_RESPONSE",
                    "Biller returned an oversized or empty response");
        }

        Map<String, Object> response;
        try {
            response = jsonParser.parseMap(exchange.body());
        } catch (JsonParseException exception) {
            return BillerResponse.timeout("INVALID_UPSTREAM_RESPONSE",
                    "Biller returned an invalid response");
        }
        String status = text(response, "status");
        String message = CredentialMasker.mask(
                text(response, "message"), settings.apiKey());
        String reference = firstText(response, "billerReference", "reference");
        String eventId = firstText(response, "eventId", "event_id");
        String errorCode = firstText(response, "code", "errorCode");
        if (exchange.statusCode() == 202 && status == null) {
            return new BillerResponse(BillerResult.ACCEPTED, reference, eventId, null,
                    "Biller accepted the request");
        }

        return switch (normalizeStatus(status)) {
            case ACCEPTED -> new BillerResponse(BillerResult.ACCEPTED, reference, eventId,
                    safeCode(errorCode, settings.apiKey()),
                    defaultMessage(message, "Biller accepted the request"));
            case SUCCESS -> new BillerResponse(BillerResult.SUCCESS, reference, eventId,
                    null, defaultMessage(message, "Biller completed the payment"));
            case FAILED -> new BillerResponse(BillerResult.FAILED, reference, eventId,
                    safeCode(errorCode, settings.apiKey()),
                    defaultMessage(message, "Biller rejected the payment"));
            case TIMEOUT -> BillerResponse.timeout("UNKNOWN_UPSTREAM_STATUS",
                    "Biller returned an unrecognized payment status");
        };
    }

    private BillerResult normalizeStatus(String status) {
        if (status == null) {
            return BillerResult.TIMEOUT;
        }
        return switch (status.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "ACCEPTED", "PENDING", "PROCESSING" -> BillerResult.ACCEPTED;
            case "SUCCESS", "COMPLETED", "PAID" -> BillerResult.SUCCESS;
            case "FAILED", "REFUSED", "REJECTED" -> BillerResult.FAILED;
            default -> BillerResult.TIMEOUT;
        };
    }

    private String text(Map<String, Object> response, String field) {
        Object value = response.get(field);
        return value == null ? null : value.toString();
    }

    private String firstText(Map<String, Object> response, String first, String second) {
        String value = text(response, first);
        return value == null || value.isBlank() ? text(response, second) : value;
    }

    private String safeCode(String code, String credential) {
        if (code == null || code.isBlank()) {
            return "BILLER_REJECTED";
        }
        String sanitized = CredentialMasker.mask(code, credential);
        return sanitized.substring(0, Math.min(sanitized.length(), 100));
    }

    private String defaultMessage(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
