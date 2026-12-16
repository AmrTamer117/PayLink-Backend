package com.paylink.common.service;

import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.Configuration;
import com.paylink.common.repository.ConfigurationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ConfigurationService {

    public static final String DAILY_LIMIT_BASIC = "DAILY_LIMIT_BASIC";
    public static final String DAILY_LIMIT_VERIFIED = "DAILY_LIMIT_VERIFIED";
    public static final String SINGLE_PAYMENT_MIN = "SINGLE_PAYMENT_MIN";
    public static final String SINGLE_PAYMENT_MAX = "SINGLE_PAYMENT_MAX";
    public static final String TOPUP_MIN_AMOUNT = "TOPUP_MIN_AMOUNT";
    public static final String TOPUP_MAX_AMOUNT = "TOPUP_MAX_AMOUNT";
    public static final String BILLER_TIMEOUT_SECONDS = "BILLER_TIMEOUT_SECONDS";
    public static final String UNKNOWN_RETRY_MINUTES = "UNKNOWN_RETRY_MINUTES";
    public static final String NOTIFICATION_MAX_RETRIES = "NOTIFICATION_MAX_RETRIES";
    public static final String NOTIFICATION_RETRY_SECONDS = "NOTIFICATION_RETRY_SECONDS";
    public static final String INQUIRY_TTL_MINUTES = "INQUIRY_TTL_MINUTES";

    private final ConfigurationRepository configurationRepository;

    public BigDecimal getDecimal(String key) {
        String raw = getString(key);
        try {
            return new BigDecimal(raw);
        } catch (NumberFormatException ex) {
            throw new IllegalStateException("Invalid decimal value for configuration key '" + key + "': " + raw, ex);
        }
    }

    public int getInt(String key) {
        String raw = getString(key);
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            throw new IllegalStateException("Invalid integer value for configuration key '" + key + "': " + raw, ex);
        }
    }

    public String getString(String key) {
        Configuration config = configurationRepository.findByConfigKey(key)
                .orElseThrow(() -> new ResourceNotFoundException("Configuration key not found: " + key));
        if (config.getValue() == null || config.getValue().trim().isEmpty()) {
            throw new IllegalStateException("Configuration key '" + key + "' has a blank value");
        }
        return config.getValue().trim();
    }

    public List<Integer> getIntList(String key) {
        String raw = getString(key);
        String[] parts = raw.split(",");
        List<Integer> values = new ArrayList<>(parts.length);
        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                throw new IllegalStateException(
                        "Invalid integer list for configuration key '" + key + "': " + raw
                );
            }
            try {
                values.add(Integer.parseInt(trimmed));
            } catch (NumberFormatException ex) {
                throw new IllegalStateException(
                        "Invalid integer element '" + trimmed + "' for configuration key '" + key + "'",
                        ex
                );
            }
        }
        return List.copyOf(values);
    }
}
