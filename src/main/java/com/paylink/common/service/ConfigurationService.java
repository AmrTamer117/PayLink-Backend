package com.paylink.common.service;

import com.paylink.common.repository.ConfigurationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

@Service
@RequiredArgsConstructor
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
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public int getInt(String key) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public String getString(String key) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public List<Integer> getIntList(String key) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
