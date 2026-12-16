package com.paylink.integration.adapter;

import java.util.regex.Pattern;

public final class CredentialMasker {

    private static final Pattern NAMED_CREDENTIAL = Pattern.compile(
            "(?i)(authorization|api[-_ ]?key|access[-_ ]?token|password)(\\s*[:=]\\s*)[^\\s,;]+");

    private CredentialMasker() {
    }

    public static String mask(String value, String credential) {
        if (value == null) {
            return null;
        }
        String sanitized = credential == null || credential.isBlank()
                ? value : value.replace(credential, "[REDACTED]");
        return NAMED_CREDENTIAL.matcher(sanitized)
                .replaceAll("$1$2[REDACTED]");
    }
}
