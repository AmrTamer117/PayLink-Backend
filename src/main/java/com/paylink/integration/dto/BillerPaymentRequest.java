package com.paylink.integration.dto;

import java.math.BigDecimal;
import java.util.Map;

public record BillerPaymentRequest(
        String billerCode,
        String paymentReference,
        BigDecimal amount,
        String currency,
        Map<String, Object> inputValues
) {

    public String getInput(String... keys) {
        if (inputValues == null) {
            return null;
        }
        for (String key : keys) {
            Object val = inputValues.get(key);
            if (val != null) {
                String text = val.toString().trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return null;
    }
}
