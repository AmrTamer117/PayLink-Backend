package com.paylink.integration.factory;

import com.paylink.common.exception.BillerIntegrationException;
import com.paylink.integration.adapter.BillerAdapter;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class BillerAdapterFactory {

    private final Map<String, BillerAdapter> adaptersByCode;

    public BillerAdapterFactory(List<BillerAdapter> adapters) {
        Map<String, BillerAdapter> registry = new LinkedHashMap<>();
        if (adapters != null) {
            for (BillerAdapter adapter : adapters) {
                String normalizedCode = normalizeCode(adapter.billerCode());
                if (registry.containsKey(normalizedCode)) {
                    throw new IllegalStateException(
                            "Duplicate BillerAdapter registered for billerCode: " + normalizedCode
                    );
                }
                registry.put(normalizedCode, adapter);
            }
        }
        this.adaptersByCode = Map.copyOf(registry);
    }

    public BillerAdapter getAdapter(String billerCode) {
        if (billerCode == null || billerCode.isBlank()) {
            throw new BillerIntegrationException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_BILLER_CODE",
                    "Biller code must not be blank"
            );
        }
        String normalized = normalizeCode(billerCode);
        BillerAdapter adapter = adaptersByCode.get(normalized);
        if (adapter == null) {
            throw new BillerIntegrationException(
                    HttpStatus.NOT_FOUND,
                    "UNSUPPORTED_BILLER",
                    "No biller adapter registered for biller code: " + billerCode
            );
        }
        return adapter;
    }

    public boolean supports(String billerCode) {
        if (billerCode == null || billerCode.isBlank()) {
            return false;
        }
        return adaptersByCode.containsKey(normalizeCode(billerCode));
    }

    public Set<String> registeredBillerCodes() {
        return adaptersByCode.keySet();
    }

    private String normalizeCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalStateException("BillerAdapter.billerCode() must not be blank");
        }
        return code.trim().toUpperCase(Locale.ROOT);
    }
}
