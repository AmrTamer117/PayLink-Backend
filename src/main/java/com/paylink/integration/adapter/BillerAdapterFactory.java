package com.paylink.integration.adapter;

import com.paylink.biller.model.ProcessingMode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
public class BillerAdapterFactory {

    private final Map<String, BillerAdapter> adapters;

    public BillerAdapterFactory(List<BillerAdapter> adapters) {
        this.adapters = adapters.stream().collect(Collectors.toUnmodifiableMap(
                adapter -> normalize(adapter.billerCode()),
                Function.identity()));
    }

    public BillerAdapter forBiller(String billerCode, ProcessingMode processingMode) {
        BillerAdapter adapter = adapters.get(normalize(billerCode));
        if (adapter == null) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_CONTENT, "No adapter is configured for this biller");
        }
        if (adapter.processingMode() != processingMode) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Biller processing mode does not match its adapter");
        }
        return adapter;
    }

    private String normalize(String billerCode) {
        return billerCode == null ? "" : billerCode.trim().toUpperCase(Locale.ROOT);
    }
}
