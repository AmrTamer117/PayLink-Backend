package com.paylink.integration.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SensitiveDataMasker {

    public static final String MASK = "***MASKED***";

    private static final Pattern JSON_SECRET_PATTERN = Pattern.compile(
            "(\"(?:api[_-]?key|token|access[_-]?token|auth[_-]?token|secret|shared[_-]?secret|"
                    + "password|authorization|signature)\"\\s*:\\s*\")([^\"]*)(\")",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern XML_SECRET_PATTERN = Pattern.compile(
            "(<(?:[A-Za-z0-9_-]+:)?(?:ApiKey|Token|AccessToken|AuthToken|Secret|SharedSecret|"
                    + "Password|Authorization|Signature)[^>]*>)([^<]*)(</(?:[A-Za-z0-9_-]+:)?"
                    + "(?:ApiKey|Token|AccessToken|AuthToken|Secret|SharedSecret|Password|"
                    + "Authorization|Signature)>)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern BEARER_OR_BASIC_PATTERN = Pattern.compile(
            "(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]+"
    );

    private static final Pattern QUERY_SECRET_PATTERN = Pattern.compile(
            "(?i)([?&](?:api[_-]?key|token|access[_-]?token|secret|password)=)([^&\\s]+)"
    );

    private SensitiveDataMasker() {
    }

    public static String mask(String rawPayload) {
        return mask(rawPayload, null);
    }

    public static String mask(String rawPayload, String explicitSecret) {
        if (rawPayload == null || rawPayload.isEmpty()) {
            return rawPayload;
        }
        String sanitized = JSON_SECRET_PATTERN.matcher(rawPayload)
                .replaceAll("$1" + Matcher.quoteReplacement(MASK) + "$3");
        sanitized = XML_SECRET_PATTERN.matcher(sanitized)
                .replaceAll("$1" + Matcher.quoteReplacement(MASK) + "$3");
        sanitized = BEARER_OR_BASIC_PATTERN.matcher(sanitized)
                .replaceAll("$1 " + Matcher.quoteReplacement(MASK));
        sanitized = QUERY_SECRET_PATTERN.matcher(sanitized)
                .replaceAll("$1" + Matcher.quoteReplacement(MASK));
        if (explicitSecret != null && !explicitSecret.isBlank()) {
            sanitized = sanitized.replace(explicitSecret, MASK);
        }
        return sanitized;
    }
}
