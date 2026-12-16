package com.paylink.reconciliation.service;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class SettlementCsvParser {

    public List<SettlementRecord> parse(String content) {
        if (content == null || content.isBlank()) {
            throw new InvalidSettlementFileException("Settlement CSV is empty");
        }

        List<List<String>> rows = parseRows(content);
        if (rows.isEmpty()) {
            throw new InvalidSettlementFileException("Settlement CSV has no header row");
        }

        List<String> headers = rows.getFirst().stream()
                .map(value -> value.trim().toLowerCase(Locale.ROOT))
                .toList();
        if (headers.getFirst().startsWith("\uFEFF")) {
            List<String> normalized = new ArrayList<>(headers);
            normalized.set(0, normalized.getFirst().substring(1));
            headers = List.copyOf(normalized);
        }
        Set<String> uniqueHeaders = new HashSet<>(headers);
        if (uniqueHeaders.size() != headers.size()) {
            throw new InvalidSettlementFileException("Settlement CSV contains duplicate headers");
        }
        for (String required : List.of("payment_reference", "status", "amount")) {
            if (!uniqueHeaders.contains(required)) {
                throw new InvalidSettlementFileException(
                        "Settlement CSV is missing required column: " + required);
            }
        }
        if (headers.size() > 100) {
            throw new InvalidSettlementFileException("Settlement CSV has too many columns");
        }

        int referenceIndex = headers.indexOf("payment_reference");
        int billerReferenceIndex = headers.indexOf("biller_reference");
        int statusIndex = headers.indexOf("status");
        int amountIndex = headers.indexOf("amount");
        List<SettlementRecord> records = new ArrayList<>();
        Set<String> references = new HashSet<>();

        for (int rowIndex = 1; rowIndex < rows.size(); rowIndex++) {
            List<String> row = rows.get(rowIndex);
            if (row.size() != headers.size()) {
                throw new InvalidSettlementFileException(
                        "Settlement CSV row " + (rowIndex + 1) + " has an incorrect column count");
            }
            String reference = row.get(referenceIndex).trim();
            if (reference.isEmpty()) {
                throw new InvalidSettlementFileException(
                        "Settlement CSV row " + (rowIndex + 1) + " has no payment_reference");
            }
            if (!references.add(reference)) {
                throw new InvalidSettlementFileException(
                        "Settlement CSV contains duplicate payment_reference: " + reference);
            }

            String status = normalizeStatus(row.get(statusIndex));
            BigDecimal amount = parseAmount(row.get(amountIndex), rowIndex + 1);
            Map<String, Object> raw = new LinkedHashMap<>();
            for (int columnIndex = 0; columnIndex < headers.size(); columnIndex++) {
                raw.put(headers.get(columnIndex), row.get(columnIndex));
            }
            records.add(new SettlementRecord(reference,
                    billerReferenceIndex < 0 ? null : blankToNull(row.get(billerReferenceIndex)),
                    status, amount, Map.copyOf(raw)));
        }
        return List.copyOf(records);
    }

    public String checksum(String content) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private List<List<String>> parseRows(String content) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean quoteClosed = false;

        for (int i = 0; i < content.length(); i++) {
            char current = content.charAt(i);
            if (quoted) {
                if (current == '"') {
                    if (i + 1 < content.length() && content.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                        quoteClosed = true;
                    }
                } else {
                    field.append(current);
                }
                continue;
            }

            if (quoteClosed && current != ',' && current != '\r' && current != '\n'
                    && !Character.isWhitespace(current)) {
                throw new InvalidSettlementFileException("Malformed quoted CSV value");
            }
            if (current == '"' && field.isEmpty() && !quoteClosed) {
                quoted = true;
            } else if (current == ',') {
                row.add(field.toString());
                field.setLength(0);
                quoteClosed = false;
            } else if (current == '\n' || current == '\r') {
                if (current == '\r' && i + 1 < content.length()
                        && content.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(field.toString());
                if (row.stream().anyMatch(value -> !value.isBlank())) {
                    rows.add(List.copyOf(row));
                }
                row.clear();
                field.setLength(0);
                quoteClosed = false;
            } else {
                field.append(current);
            }
        }

        if (quoted) {
            throw new InvalidSettlementFileException("Settlement CSV has an unterminated quoted value");
        }
        if (!row.isEmpty() || !field.isEmpty() || quoteClosed) {
            row.add(field.toString());
            if (row.stream().anyMatch(value -> !value.isBlank())) {
                rows.add(List.copyOf(row));
            }
        }
        return rows;
    }

    private BigDecimal parseAmount(String value, int rowNumber) {
        try {
            BigDecimal amount = new BigDecimal(value.trim());
            if (amount.signum() < 0) {
                throw new NumberFormatException("negative");
            }
            return amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (NumberFormatException | ArithmeticException exception) {
            throw new InvalidSettlementFileException(
                    "Settlement CSV row " + rowNumber + " has an invalid amount");
        }
    }

    private String normalizeStatus(String value) {
        String status = value.trim().toUpperCase(Locale.ROOT);
        return switch (status) {
            case "PAID", "SUCCESS", "COMPLETED" -> "COMPLETED";
            case "FAILED", "REFUSED" -> "FAILED";
            default -> throw new InvalidSettlementFileException(
                    "Unsupported final settlement status: " + value);
        };
    }

    private String blankToNull(String value) {
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
