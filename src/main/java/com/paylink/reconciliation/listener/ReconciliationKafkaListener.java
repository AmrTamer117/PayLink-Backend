package com.paylink.reconciliation.listener;

import com.paylink.common.kafka.KafkaTopics;
import com.paylink.reconciliation.event.ReconciliationRequestedEvent;
import com.paylink.reconciliation.service.ReconciliationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Kafka consumer for {@code paylink.reconciliation-events} (FR-26, Hard Case #7).
 * Delegates reconciliation execution to {@link ReconciliationService}.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "paylink.notifications.kafka.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class ReconciliationKafkaListener {

    private final ReconciliationService reconciliationService;

    @KafkaListener(
            topics = KafkaTopics.RECONCILIATION_EVENTS,
            groupId = "paylink-reconciliation",
            properties = {
                    "spring.json.trusted.packages="
                            + "com.paylink.common.event,"
                            + "com.paylink.reconciliation.event,"
                            + "com.paylink.integration.dto",
                    "spring.json.value.default.type="
                            + "com.paylink.reconciliation.event.ReconciliationRequestedEvent"
            }
    )
    public void consume(ReconciliationRequestedEvent event) {
        if (event == null || event.settlementFileId() == null) {
            log.warn("Ignoring empty reconciliation requested event");
            return;
        }
        try {
            reconciliationService.processReconciliation(event);
        } catch (RuntimeException ex) {
            log.error("Could not process reconciliation event settlementFileId={}",
                    event.settlementFileId(), ex);
            throw ex;
        }
    }
}
