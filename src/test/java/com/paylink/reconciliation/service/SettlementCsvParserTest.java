package com.paylink.reconciliation.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SettlementCsvParserTest {

    private final SettlementCsvParser parser = new SettlementCsvParser();

    @Test
    void parsesCanonicalCsvAndNormalizesFinalStatuses() {
        var records = parser.parse("""
                payment_reference,biller_reference,status,amount
                REF-1,"BILL,1",paid,350.00
                REF-2,BILL-2,refused,20
                """);

        assertEquals(2, records.size());
        assertEquals("COMPLETED", records.getFirst().status());
        assertEquals("BILL,1", records.getFirst().billerReference());
        assertEquals(new BigDecimal("350.00"), records.getFirst().amount());
        assertEquals("FAILED", records.get(1).status());
        assertEquals(new BigDecimal("20.00"), records.get(1).amount());
    }

    @Test
    void rejectsDuplicateReferencesAndInvalidMoneyPrecision() {
        assertThrows(InvalidSettlementFileException.class, () -> parser.parse("""
                payment_reference,status,amount
                REF-1,PAID,1.00
                REF-1,FAILED,1.00
                """));
        assertThrows(InvalidSettlementFileException.class, () -> parser.parse("""
                payment_reference,status,amount
                REF-1,PAID,1.001
                """));
    }

    @Test
    void rejectsMalformedRowsAndUnclosedQuotes() {
        assertThrows(InvalidSettlementFileException.class, () -> parser.parse("""
                payment_reference,status,amount
                REF-1,PAID
                """));
        assertThrows(InvalidSettlementFileException.class, () -> parser.parse(
                "payment_reference,status,amount\nREF-1,\"PAID,1.00\n"));
    }
}
