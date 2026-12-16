package com.paylink.reconciliation.service;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class NightlySettlementFileScheduler {

    private final ReconciliationService reconciliationService;

    @Scheduled(cron = "0 0 1 * * *", zone = "Africa/Cairo")
    public void markPriorDayFilesMissing() {
        reconciliationService.markPriorDayFilesMissing();
    }
}
