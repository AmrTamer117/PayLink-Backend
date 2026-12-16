package com.paylink.reconciliation.service;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SettlementFileConsumer {

    private final ReconciliationService reconciliationService;

    @Scheduled(fixedDelayString = "${paylink.reconciliation.poll-delay-ms:5000}")
    public void consumePendingSettlementFile() {
        reconciliationService.processNextPendingFile();
    }
}
