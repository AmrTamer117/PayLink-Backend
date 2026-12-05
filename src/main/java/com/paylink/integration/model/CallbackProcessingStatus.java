package com.paylink.integration.model;

public enum CallbackProcessingStatus {
    RECEIVED,
    PROCESSED,
    DUPLICATE_IGNORED,
    INVALID_SIGNATURE,
    STATE_MISMATCH
}