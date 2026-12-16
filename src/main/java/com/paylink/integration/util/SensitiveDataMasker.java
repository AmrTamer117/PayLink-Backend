package com.paylink.integration.util;

public final class SensitiveDataMasker {

    public static final String MASK = "***MASKED***";

    private SensitiveDataMasker() {
    }

    public static String mask(String rawPayload) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public static String mask(String rawPayload, String explicitSecret) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
