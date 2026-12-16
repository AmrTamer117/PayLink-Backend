package com.paylink.payment.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.biller.repository.BillerServiceRepository;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.event.PaymentCompletedEvent;
import com.paylink.common.event.PaymentFailedEvent;
import com.paylink.common.event.PaymentUnknownEvent;
import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.InsufficientFundsException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.PaymentLimitExceededException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.BillerResult;
import com.paylink.common.service.ConfigurationService;
import com.paylink.fee.service.FeeService;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.integration.util.SensitiveDataMasker;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PagedPaymentResponse;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.dto.PaymentTransitionResponse;
import com.paylink.payment.dto.SupportPaymentDetailResponse;
import com.paylink.payment.model.BillInquiry;
import com.paylink.payment.model.IdempotencyRecord;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.repository.BillInquiryRepository;
import com.paylink.payment.repository.IdempotencyRecordRepository;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.payment.repository.PaymentTransitionRepository;
import com.paylink.wallet.dto.CustomerProfileDto;
import com.paylink.wallet.dto.LedgerEntryResponse;
import com.paylink.wallet.model.AccountStatus;
import com.paylink.wallet.model.VerificationLevel;
import com.paylink.wallet.service.WalletService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

@Slf4j
@Service
public class PaymentService {

    private static final int MONEY_SCALE = 2;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int LOCK_STRIPES = 64;
    private static final ZoneId CAIRO_ZONE = ZoneId.of("Africa/Cairo");
    private static final String REJECTED_LIMIT_PREFIX = "REJECTED_LIMIT:";
    private static final String REJECTED_FUNDS_PREFIX = "REJECTED_FUNDS:";
    private static final Set<PaymentStatus> DAILY_LIMIT_COUNTED_STATES = EnumSet.of(
            PaymentStatus.FUNDS_HELD,
            PaymentStatus.SENT_TO_BILLER,
            PaymentStatus.UNKNOWN,
            PaymentStatus.COMPLETED
    );

    private final BillInquiryRepository billInquiryRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentTransitionRepository paymentTransitionRepository;
    private final IdempotencyRecordRepository idempotencyRecordRepository;
    private final PaymentTransitionService paymentTransitionService;
    private final CatalogService catalogService;
    private final BillerRepository billerRepository;
    private final BillerServiceRepository billerServiceRepository;
    private final FeeService feeService;
    private final WalletService walletService;
    private final BillerGatewayService billerGatewayService;
    private final ConfigurationService configurationService;
    private final DomainEventPublisher domainEventPublisher;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;
    private final Object[] idempotencyLockStripes = initLockStripes();
    private final Object[] resolutionLockStripes = initLockStripes();

    @Autowired
    public PaymentService(
            BillInquiryRepository billInquiryRepository,
            PaymentRepository paymentRepository,
            PaymentTransitionRepository paymentTransitionRepository,
            IdempotencyRecordRepository idempotencyRecordRepository,
            PaymentTransitionService paymentTransitionService,
            CatalogService catalogService,
            BillerRepository billerRepository,
            BillerServiceRepository billerServiceRepository,
            FeeService feeService,
            WalletService walletService,
            BillerGatewayService billerGatewayService,
            ConfigurationService configurationService,
            DomainEventPublisher domainEventPublisher,
            ObjectMapper objectMapper,
            Clock clock,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider
    ) {
        this(
                billInquiryRepository,
                paymentRepository,
                paymentTransitionRepository,
                idempotencyRecordRepository,
                paymentTransitionService,
                catalogService,
                billerRepository,
                billerServiceRepository,
                feeService,
                walletService,
                billerGatewayService,
                configurationService,
                domainEventPublisher,
                objectMapper,
                clock,
                transactionManagerProvider != null ? transactionManagerProvider.getIfAvailable() : null
        );
    }

    public PaymentService(
            BillInquiryRepository billInquiryRepository,
            PaymentRepository paymentRepository,
            PaymentTransitionRepository paymentTransitionRepository,
            IdempotencyRecordRepository idempotencyRecordRepository,
            PaymentTransitionService paymentTransitionService,
            CatalogService catalogService,
            BillerRepository billerRepository,
            BillerServiceRepository billerServiceRepository,
            FeeService feeService,
            WalletService walletService,
            BillerGatewayService billerGatewayService,
            ConfigurationService configurationService,
            DomainEventPublisher domainEventPublisher,
            ObjectMapper objectMapper,
            Clock clock,
            PlatformTransactionManager transactionManager
    ) {
        this.billInquiryRepository = billInquiryRepository;
        this.paymentRepository = paymentRepository;
        this.paymentTransitionRepository = paymentTransitionRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.paymentTransitionService = paymentTransitionService;
        this.catalogService = catalogService;
        this.billerRepository = billerRepository;
        this.billerServiceRepository = billerServiceRepository;
        this.feeService = feeService;
        this.walletService = walletService;
        this.billerGatewayService = billerGatewayService;
        this.configurationService = configurationService;
        this.domainEventPublisher = domainEventPublisher;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.transactionManager = transactionManager;
    }

    @Transactional
    public BillInquiryResponse createInquiry(Long customerId, CreateInquiryRequest request) {
        if (request == null) {
            throw new InvalidRequestException("Inquiry request is required");
        }
        Biller biller = catalogService.getActiveBiller(request.billerId());
        BillerService service = catalogService.getActiveService(request.serviceId());
        if (service.getBiller() == null || !service.getBiller().getId().equals(biller.getId())) {
            throw new InvalidRequestException("Service " + service.getId()
                    + " does not belong to biller " + biller.getId());
        }

        Map<String, Object> safeInputs = request.inputValues() != null
                ? new LinkedHashMap<>(request.inputValues())
                : new LinkedHashMap<>();
        catalogService.validateInputValues(service, safeInputs);

        BillerInquiryResponse billerInquiry = billerGatewayService.inquire(
                new BillerInquiryRequest(biller.getCode(), safeInputs)
        );

        BigDecimal billAmount = resolveInquiryAmount(billerInquiry, request.amount(), service);
        BigDecimal serviceFee = feeService.calculateFee(biller.getId(), service.getId(), billAmount)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal totalAmount = billAmount.add(serviceFee).setScale(MONEY_SCALE, RoundingMode.HALF_UP);

        int ttlMinutes = configurationService.getInt(ConfigurationService.INQUIRY_TTL_MINUTES);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(Duration.ofMinutes(Math.max(ttlMinutes, 1)));

        BillInquiry saved = billInquiryRepository.save(BillInquiry.builder()
                .customerId(customerId)
                .billerId(biller.getId())
                .serviceId(service.getId())
                .inputValues(safeInputs)
                .billAmount(billAmount)
                .serviceFee(serviceFee)
                .totalAmount(totalAmount)
                .createdAt(now)
                .expiresAt(expiresAt)
                .build());

        return new BillInquiryResponse(
                saved.getId(),
                biller.getId(),
                biller.getCode(),
                biller.getName(),
                service.getId(),
                service.getName(),
                saved.getInputValues(),
                billerInquiry != null ? billerInquiry.customerName() : null,
                saved.getBillAmount(),
                saved.getServiceFee(),
                saved.getTotalAmount(),
                "EGP",
                saved.getCreatedAt(),
                saved.getExpiresAt()
        );
    }

    @Transactional(readOnly = true)
    public BillInquiryResponse getInquiry(Long customerId, Long inquiryId) {
        BillInquiry inquiry = billInquiryRepository.findById(inquiryId)
                .orElseThrow(() -> new ResourceNotFoundException("Bill inquiry not found: " + inquiryId));
        if (!inquiry.getCustomerId().equals(customerId)) {
            throw new AccessDeniedException("Customers can only access their own bill inquiries");
        }
        Biller biller = billerRepository.findById(inquiry.getBillerId()).orElse(null);
        BillerService service = billerServiceRepository.findById(inquiry.getServiceId()).orElse(null);

        return new BillInquiryResponse(
                inquiry.getId(),
                inquiry.getBillerId(),
                biller != null ? biller.getCode() : null,
                biller != null ? biller.getName() : null,
                inquiry.getServiceId(),
                service != null ? service.getName() : null,
                inquiry.getInputValues(),
                null,
                inquiry.getBillAmount(),
                inquiry.getServiceFee(),
                inquiry.getTotalAmount(),
                "EGP",
                inquiry.getCreatedAt(),
                inquiry.getExpiresAt()
        );
    }

    public PaymentResponse pay(Long customerId, String idempotencyKey, CreatePaymentRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new InvalidRequestException("Idempotency-Key header is required");
        }
        if (request == null || request.inquiryId() == null) {
            throw new InvalidRequestException("inquiryId is required");
        }
        String trimmedKey = idempotencyKey.trim();
        String payloadHash = computePaymentPayloadHash(request);

        Object stripeLock = resolveLock(idempotencyLockStripes, customerId + ":" + trimmedKey);
        synchronized (stripeLock) {
            Optional<IdempotencyRecord> existingRecord = executeInTransaction(() ->
                    idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(customerId, trimmedKey));
            if (existingRecord.isPresent()) {
                return handleExistingIdempotencyRecord(existingRecord.get(), payloadHash);
            }

            PreparedPaymentContext prepared = executeInTransaction(() ->
                    prepareAndReservePayment(customerId, trimmedKey, payloadHash, request));

            if (prepared.limitBreachReason() != null) {
                throw new PaymentLimitExceededException(prepared.limitBreachReason());
            }
            if (prepared.insufficientFundsReason() != null) {
                throw new InsufficientFundsException(prepared.insufficientFundsReason());
            }

            // Phase 2: External biller dispatch outside DB transaction so no DB connection is held open
            BillerPaymentResponse billerResponse = billerGatewayService.pay(new BillerPaymentRequest(
                    prepared.biller().getCode(),
                    prepared.payment().getReference(),
                    prepared.payment().getBillAmount(),
                    "EGP",
                    prepared.payment().getInputValues()
            ));

            // Phase 3: Apply normalized biller outcome, ledger capture/release, events, and idempotency snapshot
            return executeInTransaction(() ->
                    finalizeBillerDispatch(prepared, billerResponse));
        }
    }

    @Transactional(readOnly = true)
    public PagedPaymentResponse getCustomerPayments(Long customerId, int page, int size) {
        if (page < 0) {
            throw new InvalidRequestException("Page index must not be negative");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidRequestException("Page size must be between 1 and " + MAX_PAGE_SIZE);
        }

        Page<Payment> resultPage = paymentRepository.findByCustomerIdOrderByCreatedAtDesc(
                customerId, PageRequest.of(page, size)
        );
        List<PaymentResponse> items = resultPage.getContent().stream()
                .map(PaymentResponse::from)
                .toList();

        return new PagedPaymentResponse(
                items,
                resultPage.getNumber(),
                resultPage.getSize(),
                resultPage.getTotalElements(),
                resultPage.getTotalPages(),
                resultPage.hasNext(),
                resultPage.hasPrevious()
        );
    }

    @Transactional(readOnly = true)
    public SupportPaymentDetailResponse getSupportPaymentDetails(String reference) {
        if (reference == null || reference.isBlank()) {
            throw new InvalidRequestException("Payment reference is required");
        }
        Payment payment = paymentRepository.findByReference(reference.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + reference));

        List<PaymentTransitionResponse> transitions = paymentTransitionRepository
                .findByPaymentOrderByTransitionedAtAsc(payment)
                .stream()
                .map(PaymentTransitionResponse::from)
                .toList();

        List<LedgerEntryResponse> ledgerEntries = walletService.getLedgerEntriesByPaymentId(payment.getId())
                .stream()
                .map(LedgerEntryResponse::from)
                .toList();

        return new SupportPaymentDetailResponse(
                PaymentResponse.from(payment),
                transitions,
                ledgerEntries
        );
    }

    public PaymentResponse resolveFromCallbackOrRecon(String paymentRef, BillerResult result, String reason) {
        return resolveFromCallbackOrRecon(paymentRef, result, reason, null, null);
    }

    public PaymentResponse resolveFromCallbackOrRecon(
            String paymentRef,
            BillerResult result,
            String reason,
            String billerReference,
            String sanitizedRawResponse
    ) {
        if (paymentRef == null || paymentRef.isBlank()) {
            throw new InvalidRequestException("Payment reference is required");
        }
        Object stripeLock = resolveLock(resolutionLockStripes, paymentRef.trim());
        synchronized (stripeLock) {
            return executeInTransaction(() -> {
                Payment payment = paymentRepository.findByReference(paymentRef.trim())
                        .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + paymentRef));

                if (payment.getState().isTerminal()) {
                    log.warn("Ignoring late/conflicting result ({}) for already-terminal payment ref={} state={}",
                            result, paymentRef, payment.getState());
                    return PaymentResponse.from(payment);
                }

                if (payment.getState() != PaymentStatus.SENT_TO_BILLER
                        && payment.getState() != PaymentStatus.UNKNOWN) {
                    log.warn("Ignoring biller result ({}) for payment ref={} in non-resolvable state={}",
                            result, paymentRef, payment.getState());
                    return PaymentResponse.from(payment);
                }

                if (result == null || result == BillerResult.ACCEPTED || result == BillerResult.TIMEOUT) {
                    return PaymentResponse.from(payment);
                }

                CustomerProfileDto profile = walletService.getCustomerProfile(payment.getCustomerId());
                String billerName = billerRepository.findById(payment.getBillerId())
                        .map(Biller::getName)
                        .orElse("Biller");
                String maskedRaw = SensitiveDataMasker.mask(sanitizedRawResponse);

                if (billerReference != null && !billerReference.isBlank()) {
                    payment.setBillerReference(billerReference);
                }
                if (maskedRaw != null) {
                    payment.setLastBillerResponse(maskedRaw);
                }

                if (result == BillerResult.SUCCESS) {
                    completePayment(payment, profile, billerName,
                            (reason != null && !reason.isBlank()) ? reason : "Payment confirmed asynchronously",
                            maskedRaw);
                } else if (result == BillerResult.FAILED) {
                    String failReason = (reason != null && !reason.isBlank())
                            ? reason
                            : "Payment failed at biller";
                    failAndRefundPayment(payment, profile, billerName, failReason, maskedRaw);
                }
                return PaymentResponse.from(payment);
            });
        }
    }

    @Transactional(readOnly = true)
    public List<PaymentResponse> findPaymentsForDate(Long billerId, LocalDate date) {
        if (billerId == null || date == null) {
            throw new InvalidRequestException("billerId and date are required");
        }
        Instant from = date.atStartOfDay(CAIRO_ZONE).toInstant();
        Instant to = date.plusDays(1).atStartOfDay(CAIRO_ZONE).toInstant();
        return paymentRepository.findByBillerIdAndCreatedAtRange(billerId, from, to).stream()
                .map(PaymentResponse::from)
                .toList();
    }

    private PreparedPaymentContext prepareAndReservePayment(
            Long customerId,
            String idempotencyKey,
            String payloadHash,
            CreatePaymentRequest request
    ) {
        Instant now = clock.instant();
        BillInquiry inquiry = billInquiryRepository.findById(request.inquiryId())
                .orElseThrow(() -> new ResourceNotFoundException("Bill inquiry not found: " + request.inquiryId()));

        if (!inquiry.getCustomerId().equals(customerId)) {
            throw new AccessDeniedException("Customers can only pay their own bill inquiries");
        }
        if (inquiry.isExpired(now)) {
            throw new InvalidRequestException("Bill inquiry has expired; please create a new inquiry");
        }
        if (request.amount() != null) {
            validateMoneyScale(request.amount(), "Payment amount");
            if (request.amount().compareTo(inquiry.getBillAmount()) != 0) {
                throw new InvalidRequestException(
                        "Partial or modified payment amounts are not allowed; full bill amount "
                                + inquiry.getBillAmount() + " EGP must be paid"
                );
            }
        }

        Biller biller = catalogService.getActiveBiller(inquiry.getBillerId());
        catalogService.getActiveService(inquiry.getServiceId());

        CustomerProfileDto profile = walletService.getCustomerProfile(customerId);
        if (isAccountBlocked(profile, now)) {
            throw new AccessDeniedException("Account is currently blocked from initiating payments");
        }

        Payment payment = paymentRepository.save(Payment.builder()
                .reference(generatePaymentReference())
                .inquiryId(inquiry.getId())
                .customerId(customerId)
                .fundingWalletId(profile.walletId())
                .billerId(biller.getId())
                .serviceId(inquiry.getServiceId())
                .inputValues(new LinkedHashMap<>(inquiry.getInputValues()))
                .billAmount(inquiry.getBillAmount())
                .serviceFee(inquiry.getServiceFee())
                .totalAmount(inquiry.getTotalAmount())
                .state(PaymentStatus.INITIATED)
                .createdAt(now)
                .build());

        IdempotencyRecord idempotencyRecord = idempotencyRecordRepository.save(IdempotencyRecord.builder()
                .customerId(customerId)
                .idempotencyKey(idempotencyKey)
                .payloadHash(payloadHash)
                .paymentId(payment.getId())
                .createdAt(now)
                .build());

        String limitBreach = checkMandatoryFr18Limits(profile, payment.getTotalAmount(), now);
        if (limitBreach != null) {
            payment.setFailureReason(limitBreach);
            paymentTransitionService.transition(payment, PaymentStatus.REJECTED, limitBreach);
            idempotencyRecord.setOriginalResult(REJECTED_LIMIT_PREFIX + limitBreach);
            idempotencyRecordRepository.save(idempotencyRecord);
            return new PreparedPaymentContext(payment, idempotencyRecord, biller, profile, limitBreach, null);
        }

        try {
            walletService.holdFunds(
                    profile.walletId(),
                    payment.getId(),
                    customerId,
                    payment.getTotalAmount(),
                    "Hold funds for payment " + payment.getReference()
            );
        } catch (InsufficientFundsException ex) {
            String reason = ex.getMessage() != null ? ex.getMessage() : "Insufficient available balance";
            payment.setFailureReason(reason);
            paymentTransitionService.transition(payment, PaymentStatus.REJECTED, reason);
            idempotencyRecord.setOriginalResult(REJECTED_FUNDS_PREFIX + reason);
            idempotencyRecordRepository.save(idempotencyRecord);
            return new PreparedPaymentContext(payment, idempotencyRecord, biller, profile, null, reason);
        }

        paymentTransitionService.transition(payment, PaymentStatus.FUNDS_HELD, "Funds reserved in customer wallet");
        paymentTransitionService.transition(
                payment, PaymentStatus.SENT_TO_BILLER, "Dispatching payment to " + biller.getCode()
        );
        return new PreparedPaymentContext(payment, idempotencyRecord, biller, profile, null, null);
    }

    private PaymentResponse finalizeBillerDispatch(
            PreparedPaymentContext ctx,
            BillerPaymentResponse billerResponse
    ) {
        Payment payment = ctx.payment();
        String maskedRaw = SensitiveDataMasker.mask(billerResponse.sanitizedRawResponse());
        if (billerResponse.billerReference() != null && !billerResponse.billerReference().isBlank()) {
            payment.setBillerReference(billerResponse.billerReference());
        }
        if (maskedRaw != null) {
            payment.setLastBillerResponse(maskedRaw);
        }

        BillerResult result = billerResponse.result();
        if (result == BillerResult.SUCCESS) {
            completePayment(
                    payment,
                    ctx.profile(),
                    ctx.biller().getName(),
                    "Payment confirmed by " + ctx.biller().getCode(),
                    maskedRaw
            );
        } else if (result == BillerResult.FAILED) {
            String failReason = (billerResponse.failureReason() != null && !billerResponse.failureReason().isBlank())
                    ? billerResponse.failureReason()
                    : "Payment rejected by " + ctx.biller().getName();
            failAndRefundPayment(payment, ctx.profile(), ctx.biller().getName(), failReason, maskedRaw);
        } else if (result == BillerResult.TIMEOUT) {
            markPaymentUnknown(payment, ctx.profile(), ctx.biller().getName(), billerResponse.failureReason(),
                    maskedRaw);
        } else {
            // BillerResult.ACCEPTED (TopUpNet async) -> remain in SENT_TO_BILLER with funds held awaiting callback
            paymentRepository.save(payment);
        }

        PaymentResponse response = PaymentResponse.from(payment);
        ctx.idempotencyRecord().setOriginalResult(objectMapper.writeValueAsString(response));
        idempotencyRecordRepository.save(ctx.idempotencyRecord());
        return response;
    }

    private void completePayment(
            Payment payment,
            CustomerProfileDto profile,
            String billerName,
            String reason,
            String sanitizedBillerResponse
    ) {
        walletService.captureHold(
                payment.getFundingWalletId(),
                payment.getId(),
                payment.getCustomerId(),
                payment.getTotalAmount(),
                payment.getServiceFee(),
                "Capture confirmed payment " + payment.getReference()
        );
        payment.setCompletedAt(clock.instant());
        payment.setNextRetryAt(null);
        paymentTransitionService.transition(payment, PaymentStatus.COMPLETED, reason, sanitizedBillerResponse);

        domainEventPublisher.publish(new PaymentCompletedEvent(
                payment.getReference(),
                payment.getCustomerId(),
                profile.phoneNumber(),
                billerName,
                payment.getBillAmount(),
                payment.getServiceFee(),
                payment.getTotalAmount(),
                null,
                profile.preferredLanguage()
        ));
    }

    private void failAndRefundPayment(
            Payment payment,
            CustomerProfileDto profile,
            String billerName,
            String failureReason,
            String sanitizedBillerResponse
    ) {
        payment.setFailureReason(failureReason);
        payment.setNextRetryAt(null);
        paymentTransitionService.transition(payment, PaymentStatus.FAILED, failureReason, sanitizedBillerResponse);

        walletService.releaseHold(
                payment.getFundingWalletId(),
                payment.getId(),
                payment.getCustomerId(),
                payment.getTotalAmount(),
                "Release hold after failed payment " + payment.getReference()
        );
        paymentTransitionService.transition(
                payment, PaymentStatus.REFUNDED, "Held funds released back to customer wallet"
        );

        domainEventPublisher.publish(new PaymentFailedEvent(
                payment.getReference(),
                payment.getCustomerId(),
                profile.phoneNumber(),
                billerName,
                payment.getBillAmount(),
                payment.getServiceFee(),
                payment.getTotalAmount(),
                failureReason,
                profile.preferredLanguage()
        ));
    }

    private void markPaymentUnknown(
            Payment payment,
            CustomerProfileDto profile,
            String billerName,
            String timeoutReason,
            String sanitizedBillerResponse
    ) {
        List<Integer> retryMinutes = configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES);
        int firstOffset = retryMinutes.isEmpty() ? 1 : retryMinutes.getFirst();
        Instant firstRetryAt = clock.instant().plus(Duration.ofMinutes(firstOffset));
        String reason = (timeoutReason != null && !timeoutReason.isBlank())
                ? timeoutReason
                : "Biller timed out; payment outcome is pending verification";

        payment.setFailureReason(reason);
        payment.setUnknownRetryCount(0);
        payment.setNextRetryAt(firstRetryAt);
        paymentTransitionService.transition(payment, PaymentStatus.UNKNOWN, reason, sanitizedBillerResponse);

        domainEventPublisher.publish(new PaymentUnknownEvent(
                payment.getReference(),
                payment.getCustomerId(),
                profile.phoneNumber(),
                billerName,
                payment.getBillAmount(),
                payment.getServiceFee(),
                payment.getTotalAmount(),
                reason,
                profile.preferredLanguage()
        ));
    }

    private String checkMandatoryFr18Limits(CustomerProfileDto profile, BigDecimal totalAmount, Instant now) {
        BigDecimal singleMin = configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MIN)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal singleMax = configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MAX)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);

        if (totalAmount.compareTo(singleMin) < 0 || totalAmount.compareTo(singleMax) > 0) {
            return "Total payment amount " + totalAmount
                    + " EGP is outside the allowed single-payment range ("
                    + singleMin + " to " + singleMax + " EGP)";
        }

        String dailyKey = (profile.verificationLevel() == VerificationLevel.VERIFIED)
                ? ConfigurationService.DAILY_LIMIT_VERIFIED
                : ConfigurationService.DAILY_LIMIT_BASIC;
        BigDecimal dailyLimit = configurationService.getDecimal(dailyKey)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);

        LocalDate todayCairo = now.atZone(CAIRO_ZONE).toLocalDate();
        Instant dayStart = todayCairo.atStartOfDay(CAIRO_ZONE).toInstant();
        Instant dayEnd = todayCairo.plusDays(1).atStartOfDay(CAIRO_ZONE).toInstant();

        BigDecimal todayUsed = paymentRepository.sumTotalAmountByCustomerIdAndStatesBetween(
                profile.userId(), DAILY_LIMIT_COUNTED_STATES, dayStart, dayEnd
        );
        BigDecimal safeUsed = (todayUsed != null)
                ? todayUsed.setScale(MONEY_SCALE, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP);

        if (safeUsed.add(totalAmount).compareTo(dailyLimit) > 0) {
            return "Payment of " + totalAmount + " EGP exceeds daily limit of " + dailyLimit
                    + " EGP for " + profile.verificationLevel() + " tier (already used today: " + safeUsed + " EGP)";
        }
        return null;
    }

    private PaymentResponse handleExistingIdempotencyRecord(IdempotencyRecord existing, String payloadHash) {
        if (!existing.getPayloadHash().equals(payloadHash)) {
            throw new BusinessConflictException(
                    "IDEMPOTENCY_KEY_CONFLICT",
                    "Idempotency-Key was already used with a different payment payload"
            );
        }
        String stored = existing.getOriginalResult();
        if (stored != null) {
            if (stored.startsWith(REJECTED_LIMIT_PREFIX)) {
                throw new PaymentLimitExceededException(stored.substring(REJECTED_LIMIT_PREFIX.length()));
            }
            if (stored.startsWith(REJECTED_FUNDS_PREFIX)) {
                throw new InsufficientFundsException(stored.substring(REJECTED_FUNDS_PREFIX.length()));
            }
            return objectMapper.readValue(stored, PaymentResponse.class);
        }
        if (existing.getPaymentId() != null) {
            Payment payment = paymentRepository.findById(existing.getPaymentId())
                    .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + existing.getPaymentId()));
            return PaymentResponse.from(payment);
        }
        throw new BusinessConflictException("IDEMPOTENCY_IN_PROGRESS", "Original payment request is still processing");
    }

    private BigDecimal resolveInquiryAmount(
            BillerInquiryResponse billerInquiry,
            BigDecimal requestedAmount,
            BillerService service
    ) {
        if (billerInquiry != null && billerInquiry.amountDue() != null) {
            BigDecimal due = billerInquiry.amountDue().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            if (requestedAmount != null) {
                validateMoneyScale(requestedAmount, "Bill amount");
                if (requestedAmount.compareTo(due) != 0) {
                    throw new InvalidRequestException(
                            "Requested amount must match exact billed amount " + due + " EGP"
                    );
                }
            }
            return due;
        }

        if (requestedAmount == null || requestedAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException("A positive amount is required for this biller service");
        }
        BigDecimal scaled = validateMoneyScale(requestedAmount, "Amount");
        if (service.getMinAmount() != null && scaled.compareTo(service.getMinAmount()) < 0) {
            throw new InvalidRequestException("Amount is below service minimum of " + service.getMinAmount() + " EGP");
        }
        if (service.getMaxAmount() != null && scaled.compareTo(service.getMaxAmount()) > 0) {
            throw new InvalidRequestException("Amount exceeds service maximum of " + service.getMaxAmount() + " EGP");
        }
        return scaled;
    }

    private BigDecimal validateMoneyScale(BigDecimal value, String label) {
        if (value.stripTrailingZeros().scale() > MONEY_SCALE) {
            throw new InvalidRequestException(label + " must have at most 2 decimal places");
        }
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private boolean isAccountBlocked(CustomerProfileDto profile, Instant now) {
        if (profile.manuallyBlocked() || profile.status() == AccountStatus.BLOCKED) {
            return true;
        }
        return profile.blockedUntil() != null && now.isBefore(profile.blockedUntil());
    }

    private String computePaymentPayloadHash(CreatePaymentRequest request) {
        String amountPart = (request.amount() != null)
                ? request.amount().stripTrailingZeros().toPlainString()
                : "";
        String canonical = "inquiryId=" + request.inquiryId() + "|amount=" + amountPart;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private String generatePaymentReference() {
        return "PAY-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(Locale.ROOT);
    }

    private <T> T executeInTransaction(Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        return template.execute(status -> action.get());
    }

    private Object resolveLock(Object[] stripes, String key) {
        return stripes[Math.floorMod(key.hashCode(), stripes.length)];
    }

    private static Object[] initLockStripes() {
        Object[] stripes = new Object[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }

    private record PreparedPaymentContext(
            Payment payment,
            IdempotencyRecord idempotencyRecord,
            Biller biller,
            CustomerProfileDto profile,
            String limitBreachReason,
            String insufficientFundsReason
    ) {
    }
}
