package com.paylink.integration.config;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;

@Component
public class BillerIntegrationSettings {

    private static final int MAX_TIMEOUT_SECONDS = 10;

    private final Environment environment;

    public BillerIntegrationSettings(Environment environment) {
        this.environment = environment;
    }

    public AdapterSettings forBiller(String billerCode, int configuredTimeoutSeconds) {
        String normalizedCode = normalizeCode(billerCode);
        String prefix = "PAYLINK_INTEGRATION_" + normalizedCode;
        String endpointValue = requiredSetting(prefix + "_ENDPOINT_URL");
        String apiKey = requiredSetting(prefix + "_API_KEY");
        URI endpoint = URI.create(endpointValue);
        if (!"https".equalsIgnoreCase(endpoint.getScheme())
                && !"http".equalsIgnoreCase(endpoint.getScheme())) {
            throw new IllegalStateException("Biller endpoint must use HTTP or HTTPS");
        }
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null
                || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null) {
            throw new IllegalStateException("Biller endpoint URL is invalid");
        }

        int timeoutSeconds = Math.clamp(configuredTimeoutSeconds, 1, MAX_TIMEOUT_SECONDS);
        return new AdapterSettings(endpoint, apiKey, Duration.ofSeconds(timeoutSeconds));
    }

    public String callbackSecret(String billerCode) {
        return requiredSetting("PAYLINK_INTEGRATION_" + normalizeCode(billerCode)
                + "_CALLBACK_SECRET");
    }

    private String requiredSetting(String name) {
        String value = environment.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Required biller integration setting is missing: " + name);
        }
        return value;
    }

    private String normalizeCode(String billerCode) {
        if (billerCode == null || !billerCode.matches("[A-Za-z0-9_-]{1,50}")) {
            throw new IllegalArgumentException("Invalid biller code");
        }
        return billerCode.replace('-', '_').toUpperCase(Locale.ROOT);
    }

    public record AdapterSettings(URI endpoint, String apiKey, Duration timeout) {
        @Override
        public String toString() {
            String safeEndpoint = endpoint.getScheme() + "://" + endpoint.getAuthority()
                    + endpoint.getPath();
            return "AdapterSettings[endpoint=" + safeEndpoint + ", apiKey=[REDACTED], timeout="
                    + timeout + "]";
        }
    }
}
