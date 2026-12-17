package com.paylink.reconciliation.listener;

import com.paylink.reconciliation.event.ReconciliationRequestedEvent;
import com.paylink.reconciliation.service.ReconciliationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class ReconciliationKafkaListenerTest {

    @Mock
    private ReconciliationService reconciliationService;

    private ReconciliationKafkaListener listener;

    @BeforeEach
    void setUp() {
        listener = new ReconciliationKafkaListener(reconciliationService);
    }

    @Test
    void consume_NullOrMissingSettlementFileId_SafelyIgnored() {
        listener.consume(null);
        listener.consume(new ReconciliationRequestedEvent(
                null, 1L, "ELECTROCO", LocalDate.of(2026, 12, 16), List.of()
        ));

        verifyNoInteractions(reconciliationService);
    }

    @Test
    void consume_ValidEvent_DelegatesToReconciliationService() {
        ReconciliationRequestedEvent event = new ReconciliationRequestedEvent(
                100L, 1L, "ELECTROCO", LocalDate.of(2026, 12, 16), List.of()
        );

        listener.consume(event);

        verify(reconciliationService).processReconciliation(event);
    }

    @Test
    void consume_ServiceThrowsRuntimeException_RethrowsForKafkaRetryHandling() {
        ReconciliationRequestedEvent event = new ReconciliationRequestedEvent(
                100L, 1L, "ELECTROCO", LocalDate.of(2026, 12, 16), List.of()
        );
        doThrow(new IllegalStateException("DB deadlock"))
                .when(reconciliationService).processReconciliation(event);

        assertThatThrownBy(() -> listener.consume(event))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DB deadlock");
    }
}
