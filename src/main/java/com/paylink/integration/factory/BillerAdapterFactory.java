package com.paylink.integration.factory;

import com.paylink.integration.adapter.BillerAdapter;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

@Component
public class BillerAdapterFactory {

    public BillerAdapterFactory(List<BillerAdapter> adapters) {
        // Stub for TDD Red phase
    }

    public BillerAdapter getAdapter(String billerCode) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public boolean supports(String billerCode) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public Set<String> registeredBillerCodes() {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
