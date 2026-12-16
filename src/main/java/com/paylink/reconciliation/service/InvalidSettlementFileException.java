package com.paylink.reconciliation.service;

public class InvalidSettlementFileException extends RuntimeException {

    public InvalidSettlementFileException(String message) {
        super(message);
    }
}
