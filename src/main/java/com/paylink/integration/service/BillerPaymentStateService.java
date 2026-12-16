package com.paylink.integration.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.common.model.BillerResult;
import com.paylink.common.service.AuditService;
import com.paylink.integration.dto.BillerResponse;
import com.paylink.integration.dto.CallbackAcknowledgement;
import com.paylink.integration.dto.CallbackPayload;
import com.paylink.integration.dto.SubmissionContext;
import com.paylink.integration.model.BillerCallback;
import com.paylink.integration.model.CallbackProcessingStatus;
import com.paylink.integration.repository.BillerCallbackRepository;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.model.PaymentTransition;
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.LedgerEntry;
import com.paylink.wallet.model.TransactionType;
import com.paylink.wallet.model.Wallet;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class BillerPaymentStateService {

    private final EntityManager entityManager;
    private final BillerRepository billerRepository;
    private final BillerCallbackRepository callbackRepository;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public SubmissionContext getSubmissionContext(Long paymentId) {
        Payment payment = entityManager.find(Payment.class, paymentId);
        if (payment == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        }
        if (payment.getState() != PaymentStatus.FUNDS_HELD) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Payment must have held funds before biller submission");
        }
        Biller biller = billerRepository.findById(payment.getBillerId())
                .orElseThrow(() -> new IllegalStateException("Payment biller was not found"));
        ensureBillerActive(biller);
        return context(payment, biller);
    }

    @Transactional
    public SubmissionContext markSentToBiller(Long paymentId) {
        Payment payment = entityManager.find(
                Payment.class, paymentId, LockModeType.PESSIMISTIC_WRITE);
        if (payment == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        }
        if (payment.getState() != PaymentStatus.FUNDS_HELD) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Payment must have held funds before biller submission");
        }
        Biller biller = billerRepository.findById(payment.getBillerId())
                .orElseThrow(() -> new IllegalStateException("Payment biller was not found"));
        ensureBillerActive(biller);
        transition(payment, PaymentStatus.SENT_TO_BILLER, "BILLER_SUBMISSION_STARTED",
                "Payment submitted to biller");
        return context(payment, biller);
    }

    @Transactional
    public PaymentStatus applyGatewayResponse(Long paymentId, BillerResponse response) {
        Payment payment = entityManager.find(
                Payment.class, paymentId, LockModeType.PESSIMISTIC_WRITE);
        if (payment == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        }
        if (!isAwaitingBiller(payment.getState())) {
            return payment.getState();
        }
        if (response.billerReference() != null) {
            payment.setBillerReference(response.billerReference());
        }
        payment.setLastBillerResponse(limit(response.message(), 500));
        PaymentStatus target = targetState(response.result());
        if (target == null) {
            return payment.getState();
        }
        applyTerminalState(payment, target, limit(response.message(), 500), "BILLER_RESPONSE");
        return payment.getState();
    }

    @Transactional
    public CallbackAcknowledgement processCallback(String billerCode, CallbackPayload payload,
                                                    String payloadHash) {
        Biller biller = billerRepository.findByCodeIgnoreCase(billerCode)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Biller not found"));
        entityManager.find(Biller.class, biller.getId(), LockModeType.PESSIMISTIC_WRITE);

        var existingCallback = callbackRepository.findByBillerIdAndExternalEventId(
                biller.getId(), payload.eventId());
        if (existingCallback.isPresent()) {
            return new CallbackAcknowledgement(payload.eventId(),
                    CallbackProcessingStatus.DUPLICATE_IGNORED, true);
        }

        Map<String, Object> safePayload = toSafePayload(payload);
        BillerCallback callback = BillerCallback.builder()
                .billerId(biller.getId())
                .callbackReference(payload.paymentReference())
                .externalEventId(payload.eventId())
                .payloadHash(payloadHash)
                .payload(safePayload)
                .processingStatus(CallbackProcessingStatus.RECEIVED)
                .build();
        entityManager.persist(callback);

        Payment payment = findPaymentForUpdate(biller.getId(), payload.paymentReference());
        BillerResult result = BillerStatusNormalizer.normalize(payload.status());
        if (payment == null || !isAwaitingBiller(payment.getState())
                || (result != BillerResult.SUCCESS && result != BillerResult.FAILED)) {
            callback.setProcessingStatus(CallbackProcessingStatus.STATE_MISMATCH);
            callback.setProcessedAt(Instant.now());
            return new CallbackAcknowledgement(payload.eventId(),
                    CallbackProcessingStatus.STATE_MISMATCH, false);
        }

        PaymentStatus target = targetState(result);
        payment.setBillerReference(payload.billerReference());
        String message = limit(payload.message(), 500);
        payment.setLastBillerResponse(message);
        applyTerminalState(payment, target, message, "BILLER_CALLBACK");
        callback.setPaymentId(payment.getId());
        callback.setProcessingStatus(CallbackProcessingStatus.PROCESSED);
        callback.setProcessedAt(Instant.now());
        return new CallbackAcknowledgement(payload.eventId(),
                CallbackProcessingStatus.PROCESSED, false);
    }

    private Payment findPaymentForUpdate(Long billerId, String paymentReference) {
        return entityManager.createQuery(
                        "select payment from Payment payment "
                                + "where payment.billerId = :billerId "
                                + "and payment.reference = :reference",
                        Payment.class)
                .setParameter("billerId", billerId)
                .setParameter("reference", paymentReference)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    private void applyTerminalState(Payment payment, PaymentStatus target,
                                    String reason, String event) {
        PaymentStatus previous = payment.getState();
        if (previous == target) {
            return;
        }
        if (target == PaymentStatus.COMPLETED) {
            captureHeldFunds(payment, reason);
            payment.setCompletedAt(Instant.now());
            payment.setFailureReason(null);
            transition(payment, target, event, reason);
            return;
        }
        if (target == PaymentStatus.FAILED) {
            payment.setFailureReason(reason);
            transition(payment, target, event, reason);
            releaseHeldFunds(payment, reason);
            transition(payment, PaymentStatus.REFUNDED,
                    "BILLER_FAILURE_REFUND", reason);
            return;
        }
        if (target == PaymentStatus.UNKNOWN) {
            payment.setFailureReason(reason);
            transition(payment, target, event, reason);
        }
    }

    private void transition(Payment payment, PaymentStatus target, String event, String reason) {
        PaymentStatus previous = payment.getState();
        payment.setState(target);
        PaymentTransition transition = PaymentTransition.builder()
                .payment(payment)
                .fromState(previous)
                .toState(target)
                .event(event)
                .reason(reason)
                .billerResponse(reason)
                .transitionedAt(Instant.now())
                .build();
        payment.getTransitions().add(transition);
        entityManager.persist(transition);
        auditService.record(null, event, "PAYMENT", payment.getId(),
                Map.of("state", previous.name()), Map.of("state", target.name()),
                auditReason(reason));
    }

    private SubmissionContext context(Payment payment, Biller biller) {
        return new SubmissionContext(payment.getId(), biller.getId(), biller.getCode(),
                biller.getIntegrationType(), biller.getTimeoutSeconds(),
                payment.getReference(), payment.getBillAmount(),
                payment.getInputValues(), payment.getState());
    }

    private void ensureBillerActive(Biller biller) {
        if (!biller.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Biller is not active");
        }
    }

    private void captureHeldFunds(Payment payment, String reason) {
        Wallet wallet = requireWallet(payment);
        BigDecimal heldBalance = heldBalance(wallet.getId());
        if (heldBalance.compareTo(payment.getTotalAmount()) < 0) {
            throw new IllegalStateException("Held balance is insufficient to capture payment funds");
        }
        String ledgerReason = ledgerReason(reason);
        entityManager.persist(LedgerEntry.builder()
                .walletId(wallet.getId())
                .paymentId(payment.getId())
                .entryType(TransactionType.CHARGE)
                .balanceType(BalanceBucket.HELD)
                .amount(payment.getTotalAmount().negate())
                .reason(ledgerReason)
                .build());
        auditService.record(null, "CAPTURE_PAYMENT_HOLD", "PAYMENT", payment.getId(),
                Map.of("heldAmount", payment.getTotalAmount()),
                Map.of("capturedAmount", payment.getTotalAmount(), "walletId", wallet.getId()),
                auditReason(reason));
    }

    private void releaseHeldFunds(Payment payment, String reason) {
        Wallet wallet = requireWallet(payment);
        BigDecimal heldBalance = heldBalance(wallet.getId());
        if (heldBalance.compareTo(payment.getTotalAmount()) < 0) {
            throw new IllegalStateException("Held balance is insufficient to release payment funds");
        }
        String ledgerReason = ledgerReason(reason);
        entityManager.persist(ledgerEntry(wallet.getId(), payment.getId(), BalanceBucket.HELD,
                payment.getTotalAmount().negate(), ledgerReason));
        entityManager.persist(ledgerEntry(wallet.getId(), payment.getId(), BalanceBucket.AVAILABLE,
                payment.getTotalAmount(), ledgerReason));
        auditService.record(null, "RELEASE_PAYMENT_HOLD", "PAYMENT", payment.getId(),
                Map.of("heldAmount", payment.getTotalAmount()),
                Map.of("releasedAmount", payment.getTotalAmount(), "walletId", wallet.getId()),
                auditReason(reason));
    }

    private Wallet requireWallet(Payment payment) {
        Wallet wallet = entityManager.find(
                Wallet.class, payment.getFundingWalletId(), LockModeType.PESSIMISTIC_WRITE);
        if (wallet == null) {
            throw new IllegalStateException("Payment wallet was not found");
        }
        return wallet;
    }

    private BigDecimal heldBalance(Long walletId) {
        return entityManager.createQuery(
                        "select coalesce(sum(entry.amount), 0) from LedgerEntry entry "
                                + "where entry.walletId = :walletId and entry.balanceType = :bucket",
                        BigDecimal.class)
                .setParameter("walletId", walletId)
                .setParameter("bucket", BalanceBucket.HELD)
                .getSingleResult();
    }

    private LedgerEntry ledgerEntry(Long walletId, Long paymentId, BalanceBucket bucket,
                                    BigDecimal amount, String reason) {
        return LedgerEntry.builder()
                .walletId(walletId)
                .paymentId(paymentId)
                .entryType(TransactionType.RELEASE)
                .balanceType(bucket)
                .amount(amount)
                .reason(reason)
                .build();
    }

    private String ledgerReason(String reason) {
        return limit(auditReason(reason), 255);
    }

    private String auditReason(String reason) {
        return reason == null || reason.isBlank() ? "Biller payment state update" : reason;
    }

    private PaymentStatus targetState(BillerResult result) {
        return switch (result) {
            case ACCEPTED -> null;
            case SUCCESS -> PaymentStatus.COMPLETED;
            case FAILED -> PaymentStatus.FAILED;
            case TIMEOUT -> PaymentStatus.UNKNOWN;
        };
    }

    private boolean isAwaitingBiller(PaymentStatus status) {
        return status == PaymentStatus.SENT_TO_BILLER || status == PaymentStatus.UNKNOWN;
    }

    private Map<String, Object> toSafePayload(CallbackPayload payload) {
        Map<String, Object> safePayload = new LinkedHashMap<>();
        safePayload.put("eventId", payload.eventId());
        safePayload.put("paymentReference", payload.paymentReference());
        safePayload.put("status", payload.status());
        if (payload.billerReference() != null) {
            safePayload.put("billerReference", payload.billerReference());
        }
        if (payload.message() != null) {
            safePayload.put("message", payload.message());
        }
        return safePayload;
    }

    private String limit(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
