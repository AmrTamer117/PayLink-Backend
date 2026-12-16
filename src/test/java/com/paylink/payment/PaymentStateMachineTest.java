package com.paylink.payment;

import com.paylink.common.exception.InvalidStateTransitionException;
import com.paylink.common.service.AuditService;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.model.PaymentTransition;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.payment.repository.PaymentTransitionRepository;
import com.paylink.payment.service.PaymentTransitionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentStateMachineTest {

    private static final Long PAYMENT_ID = 101L;
    private static final String REJECTION_AUDIT_ACTION = "PAYMENT_STATE_TRANSITION_REJECTED";

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private PaymentTransitionRepository transitionRepository;
    @Mock
    private AuditService auditService;

    private PaymentTransitionService transitionService;

    @BeforeEach
    void setUp() {
        transitionService = new PaymentTransitionService(
                paymentRepository, transitionRepository, auditService);
    }

    @ParameterizedTest
    @MethodSource("validTransitions")
    void acceptsEverySection25Transition(PaymentStatus from, PaymentStatus to) {
        Payment payment = paymentInState(from);
        when(paymentRepository.save(payment)).thenReturn(payment);
        when(transitionRepository.save(any(PaymentTransition.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        transitionService.transition(payment, to, "Section 2.5 transition");

        assertEquals(to, payment.getState());
        assertEquals(from, payment.getTransitions().getFirst().getFromState());
        assertEquals(to, payment.getTransitions().getFirst().getToState());
        verify(paymentRepository).save(payment);
        verify(transitionRepository).save(any(PaymentTransition.class));
        verify(auditService).record(
                isNull(),
                anyString(),
                eq("PAYMENT"),
                eq(PAYMENT_ID),
                eq(Map.of("state", from.name())),
                eq(Map.of("state", to.name())),
                anyString());
    }

    @ParameterizedTest
    @MethodSource("illegalTransitions")
    void rejectsUnknownRefundAndTransitionsOutOfFinalStates(
            PaymentStatus from, PaymentStatus to) {
        Payment payment = paymentInState(from);

        InvalidStateTransitionException exception = assertThrows(
                InvalidStateTransitionException.class,
                () -> transitionService.transition(payment, to, "Illegal transition"));

        assertEquals(409, exception.getStatus());
        assertEquals("INVALID_STATE_TRANSITION", exception.getErrorCode());
        assertEquals(from, payment.getState());
        verify(paymentRepository, org.mockito.Mockito.never()).save(any(Payment.class));
        verify(transitionRepository, org.mockito.Mockito.never())
                .save(any(PaymentTransition.class));
        verify(auditService).record(
                isNull(),
                eq(REJECTION_AUDIT_ACTION),
                eq("PAYMENT"),
                eq(PAYMENT_ID),
                eq(Map.of("state", from.name())),
                eq(Map.of("requestedState", to.name())),
                anyString());
    }

    private Payment paymentInState(PaymentStatus state) {
        return Payment.builder()
                .id(PAYMENT_ID)
                .state(state)
                .build();
    }

    private static Stream<Arguments> validTransitions() {
        return Stream.of(
                Arguments.of(PaymentStatus.INITIATED, PaymentStatus.FUNDS_HELD),
                Arguments.of(PaymentStatus.INITIATED, PaymentStatus.REJECTED),
                Arguments.of(PaymentStatus.FUNDS_HELD, PaymentStatus.SENT_TO_BILLER),
                Arguments.of(PaymentStatus.SENT_TO_BILLER, PaymentStatus.COMPLETED),
                Arguments.of(PaymentStatus.SENT_TO_BILLER, PaymentStatus.FAILED),
                Arguments.of(PaymentStatus.SENT_TO_BILLER, PaymentStatus.UNKNOWN),
                Arguments.of(PaymentStatus.UNKNOWN, PaymentStatus.COMPLETED),
                Arguments.of(PaymentStatus.UNKNOWN, PaymentStatus.FAILED),
                Arguments.of(PaymentStatus.FAILED, PaymentStatus.REFUNDED));
    }

    private static Stream<Arguments> illegalTransitions() {
        Stream<Arguments> terminalStateDepartures = Stream.of(
                        PaymentStatus.COMPLETED,
                        PaymentStatus.REJECTED,
                        PaymentStatus.REFUNDED)
                .flatMap(from -> Stream.of(PaymentStatus.values())
                        .filter(to -> to != from)
                        .map(to -> Arguments.of(from, to)));

        return Stream.concat(
                Stream.of(Arguments.of(PaymentStatus.UNKNOWN, PaymentStatus.REFUNDED)),
                terminalStateDepartures);
    }
}
