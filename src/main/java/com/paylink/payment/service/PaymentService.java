package com.paylink.payment.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

@Slf4j
@Service
public class PaymentService {

    private static final int MONEY_SCALE = 2;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 100;
    private static final int MAX_BILLER_REF_LENGTH = 100;
    private static final int MAX_FAILURE_REASON_LENGTH = 500;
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
    private static final Set<PaymentStatus> CONSUMED_INQUIRY_STATES = EnumSet.of(
            PaymentStatus.INITIATED,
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
    private final FeeService feeService;
    private final WalletService walletService;
    private final BillerGatewayService billerGatewayService;
    private final ConfigurationService configurationService;
    private final DomainEventPublisher domainEventPublisher;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;
    private final ConcurrentHashMap<String, KeyLock> idempotencyLocks = new ConcurrentHashMap<>();
    private final Object[] inquiryLockStripes = initLockStripes();
    private final Object[] resolutionLockStripes = initLockStripes();

    @Autowired
    public PaymentService(
            BillInquiryRepository billInquiryRepository,
            PaymentRepository paymentRepository,
            PaymentTransitionRepository paymentTransitionRepository,
            IdempotencyRecordRepository idempotencyRecordRepository,
            PaymentTransitionService paymentTransitionService,
            CatalogService catalogService,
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
        this.feeService = feeService;
        this.walletService = walletService;
        this.billerGatewayService = billerGatewayService;
        this.configurationService = configurationService;
        this.domainEventPublisher = domainEventPublisher;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.transactionManager = transactionManager;
    }

    /**
     * Creates a bill inquiry quote (FR-8): validates active biller/service and dynamic input fields,
     * queries the biller (or validates customer-entered prepaid amount), computes the PayLink service
     * fee, and persists a quote locked for {@code INQUIRY_TTL_MINUTES}. External biller I/O executes
     * outside open DB transactions so connections are never held across network timeouts.
     */
    public BillInquiryResponse createInquiry(Long customerId, CreateInquiryRequest request) {
        if (request == null) {
            throw new InvalidRequestException("Inquiry request is required");
        }
        Map<String, Object> safeInputs = request.inputValues() != null
                ? new LinkedHashMap<>(request.inputValues())
                : new LinkedHashMap<>();

        ValidatedInquiryContext ctx = executeInTransaction(() ->
                validateInquiryCatalogContext(request, safeInputs));

        BillerInquiryResponse billerInquiry = billerGatewayService.inquire(
                new BillerInquiryRequest(ctx.billerCode(), safeInputs)
        );

        return executeInTransaction(() ->
                persistBillInquiry(customerId, ctx, safeInputs, billerInquiry, request.amount()));
    }

    /**
     * Retrieves a previously created {@link BillInquiry} owned by the authenticated customer.
     */
    @Transactional(readOnly = true)
    public BillInquiryResponse getInquiry(Long customerId, Long inquiryId) {
        BillInquiry inquiry = billInquiryRepository.findById(inquiryId)
                .orElseThrow(() -> new ResourceNotFoundException("Bill inquiry not found: " + inquiryId));
        if (!inquiry.getCustomerId().equals(customerId)) {
            throw new AccessDeniedException("Customers can only access their own bill inquiries");
        }
        Biller biller = catalogService.findBillerById(inquiry.getBillerId()).orElse(null);
        BillerService service = catalogService.findServiceById(inquiry.getServiceId()).orElse(null);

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

    /**
     * Executes an idempotent bill payment (FR-9, FR-10, FR-12, FR-18).
     * <ol>
     *   <li>Checks {@code (customerId, idempotencyKey)} for replay or payload-mismatch 409 Conflict.</li>
     *   <li>Validates inquiry ownership, TTL, full bill amount (OQ-21), account status, mandatory FR-18
     *       single &amp; Cairo-midnight daily limits, and holds funds in the customer wallet.</li>
     *   <li>Dispatches the payment to {@link BillerGatewayService#pay} outside an open DB transaction.</li>
     *   <li>Reloads managed entities under a per-reference lock to apply {@code SUCCESS}, {@code FAILED},
     *       {@code TIMEOUT} ({@code UNKNOWN} + retry schedule), or {@code ACCEPTED} (async callback).</li>
     * </ol>
     */
    public PaymentResponse pay(Long customerId, String idempotencyKey, CreatePaymentRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new InvalidRequestException("Idempotency-Key header is required");
        }
        String trimmedKey = idempotencyKey.trim();
        if (trimmedKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new InvalidRequestException(
                    "Idempotency-Key must not exceed " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters"
            );
        }
        if (request == null || request.inquiryId() == null) {
            throw new InvalidRequestException("inquiryId is required");
        }
        String payloadHash = computePaymentPayloadHash(request);

        String lockKey = customerId + ":" + trimmedKey;
        KeyLock keyLock = acquireIdempotencyLock(lockKey);
        try {
            synchronized (keyLock) {
                Optional<IdempotencyRecord> existingRecord = executeInTransaction(() ->
                        idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(customerId, trimmedKey));
                if (existingRecord.isPresent()) {
                    return handleExistingIdempotencyRecord(existingRecord.get(), payloadHash);
                }

                PreparedPaymentContext prepared;
                Object inquiryLock = resolveLock(inquiryLockStripes, String.valueOf(request.inquiryId()));
                synchronized (inquiryLock) {
                    prepared = executeInTransaction(() ->
                            prepareAndReservePayment(customerId, trimmedKey, payloadHash, request));
                }

                if (prepared.limitBreachReason() != null) {
                    throw new PaymentLimitExceededException(prepared.limitBreachReason());
                }
                if (prepared.insufficientFundsReason() != null) {
                    throw new InsufficientFundsException(prepared.insufficientFundsReason());
                }

                // Phase 2: External biller dispatch outside DB transaction so no DB connection is held open
                BillerPaymentResponse billerResponse = dispatchToBillerSafely(prepared);

                // Phase 3: Synchronize on payment reference so an ultra-fast async callback cannot race dispatch
                Object refLock = resolveLock(resolutionLockStripes, prepared.payment().getReference());
                synchronized (refLock) {
                    return executeInTransaction(() ->
                            finalizeBillerDispatch(prepared, billerResponse));
                }
            }
        } finally {
            releaseIdempotencyLock(lockKey, keyLock);
        }
    }

    /**
     * Returns a reverse-chronological paginated list of payments belonging to {@code customerId}.
     */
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

    /**
     * Support &amp; Admin payment audit lookup by reference (FR-20): returns payment summary,
     * chronological {@link com.paylink.payment.model.PaymentTransition} timeline with sanitized
     * biller responses (OQ-40), and all linked immutable {@link com.paylink.wallet.model.LedgerEntry} rows.
     */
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

    /**
     * Cross-module hook for Integration callbacks, Unknown retry commands, and nightly Reconciliation
     * to resolve a pending {@code SENT_TO_BILLER} or {@code UNKNOWN} payment exactly once.
     */
    public PaymentResponse resolveFromCallbackOrRecon(String paymentRef, BillerResult result, String reason) {
        return resolveFromCallbackOrRecon(paymentRef, result, reason, null, null);
    }

    /**
     * Detailed overload of {@link #resolveFromCallbackOrRecon(String, BillerResult, String)} preserving
     * biller reference and sanitized raw biller payload on the audit transition.
     */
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
        String trimmedRef = paymentRef.trim();
        Object stripeLock = resolveLock(resolutionLockStripes, trimmedRef);
        synchronized (stripeLock) {
            return executeInTransaction(() -> {
                Payment payment = paymentRepository.findByReference(trimmedRef)
                        .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + paymentRef));

                if (payment.getState().isTerminal()) {
                    log.warn("Ignoring late/conflicting result ({}) for already-terminal payment ref={} state={}",
                            result, trimmedRef, payment.getState());
                    return PaymentResponse.from(payment);
                }

                if (payment.getState() != PaymentStatus.SENT_TO_BILLER
                        && payment.getState() != PaymentStatus.UNKNOWN) {
                    log.warn("Ignoring biller result ({}) for payment ref={} in non-resolvable state={}",
                            result, trimmedRef, payment.getState());
                    return PaymentResponse.from(payment);
                }

                if (result == null || result == BillerResult.ACCEPTED || result == BillerResult.TIMEOUT) {
                    return PaymentResponse.from(payment);
                }

                CustomerProfileDto profile = walletService.getCustomerProfile(payment.getCustomerId());
                String billerName = catalogService.findBillerById(payment.getBillerId())
                        .map(Biller::getName)
                        .orElse("Biller");
                String maskedRaw = SensitiveDataMasker.mask(sanitizedRawResponse);

                if (billerReference != null && !billerReference.isBlank()) {
                    payment.setBillerReference(truncate(billerReference, MAX_BILLER_REF_LENGTH));
                }
                if (maskedRaw != null) {
                    payment.setLastBillerResponse(maskedRaw);
                }

                if (result == BillerResult.SUCCESS) {
                    payment = completePayment(payment, profile, billerName,
                            (reason != null && !reason.isBlank()) ? reason : "Payment confirmed asynchronously",
                            maskedRaw);
                } else if (result == BillerResult.FAILED) {
                    String failReason = (reason != null && !reason.isBlank())
                            ? reason
                            : "Payment failed at biller";
                    payment = failAndRefundPayment(payment, profile, billerName, failReason, maskedRaw);
                }
                return PaymentResponse.from(payment);
            });
        }
    }

    /**
     * Records an inconclusive UNKNOWN retry attempt under the per-reference lock and transaction.
     * Increments {@code unknownRetryCount} and schedules the next retry at an absolute offset from
     * {@code unknownSince} ({@code T + offset}), or clears {@code nextRetryAt} once all configured
     * retries are exhausted (leaving the payment {@code UNKNOWN} with funds held for nightly
     * reconciliation — never auto-refunded).
     */
    public void recordInconclusiveUnknownRetry(
            String paymentRef,
            List<Integer> retryOffsets,
            String sanitizedRawResponse
    ) {
        if (paymentRef == null || paymentRef.isBlank()) {
            throw new InvalidRequestException("Payment reference is required");
        }
        String trimmedRef = paymentRef.trim();
        Object stripeLock = resolveLock(resolutionLockStripes, trimmedRef);
        synchronized (stripeLock) {
            executeInTransaction(() -> {
                Payment payment = paymentRepository.findByReference(trimmedRef).orElse(null);
                if (payment == null || payment.getState() != PaymentStatus.UNKNOWN) {
                    return null;
                }

                int maxRetries = (retryOffsets != null) ? retryOffsets.size() : 0;
                if (maxRetries == 0 || payment.getUnknownRetryCount() >= maxRetries) {
                    payment.setNextRetryAt(null);
                    paymentRepository.save(payment);
                    return null;
                }

                Instant anchor = resolveUnknownAnchor(payment, retryOffsets);
                int updatedCount = payment.getUnknownRetryCount() + 1;
                payment.setUnknownRetryCount(updatedCount);

                String maskedRaw = SensitiveDataMasker.mask(sanitizedRawResponse);
                if (maskedRaw != null) {
                    payment.setLastBillerResponse(maskedRaw);
                }

                if (updatedCount < maxRetries) {
                    int nextOffsetMinutes = retryOffsets.get(updatedCount);
                    payment.setNextRetryAt(anchor.plus(Duration.ofMinutes(nextOffsetMinutes)));
                } else {
                    payment.setNextRetryAt(null);
                }

                paymentRepository.save(payment);
                return null;
            });
        }
    }

    /**
     * Cross-module hook for Reconciliation &amp; reporting: returns all payments created for a biller
     * on the specified {@code Africa/Cairo} business date.
     */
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

    private ValidatedInquiryContext validateInquiryCatalogContext(
            CreateInquiryRequest request,
            Map<String, Object> safeInputs
    ) {
        Biller biller = catalogService.getActiveBiller(request.billerId());
        BillerService service = catalogService.getActiveService(request.serviceId());
        if (service.getBiller() == null || !service.getBiller().getId().equals(biller.getId())) {
            throw new InvalidRequestException("Service " + service.getId()
                    + " does not belong to biller " + biller.getId());
        }
        catalogService.validateInputValues(service, safeInputs);
        return new ValidatedInquiryContext(
                biller.getId(),
                biller.getCode(),
                biller.getName(),
                service.getId(),
                service.getName(),
                service.getMinAmount(),
                service.getMaxAmount()
        );
    }

    private BillInquiryResponse persistBillInquiry(
            Long customerId,
            ValidatedInquiryContext ctx,
            Map<String, Object> safeInputs,
            BillerInquiryResponse billerInquiry,
            BigDecimal requestedAmount
    ) {
        BigDecimal billAmount = resolveInquiryAmount(
                billerInquiry, requestedAmount, ctx.minAmount(), ctx.maxAmount()
        );
        BigDecimal serviceFee = feeService.calculateFee(ctx.billerId(), ctx.serviceId(), billAmount)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal totalAmount = billAmount.add(serviceFee).setScale(MONEY_SCALE, RoundingMode.HALF_UP);

        int ttlMinutes = configurationService.getInt(ConfigurationService.INQUIRY_TTL_MINUTES);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(Duration.ofMinutes(Math.max(ttlMinutes, 1)));

        BillInquiry saved = billInquiryRepository.save(BillInquiry.builder()
                .customerId(customerId)
                .billerId(ctx.billerId())
                .serviceId(ctx.serviceId())
                .inputValues(safeInputs)
                .billAmount(billAmount)
                .serviceFee(serviceFee)
                .totalAmount(totalAmount)
                .createdAt(now)
                .expiresAt(expiresAt)
                .build());

        return new BillInquiryResponse(
                saved.getId(),
                ctx.billerId(),
                ctx.billerCode(),
                ctx.billerName(),
                ctx.serviceId(),
                ctx.serviceName(),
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
        if (paymentRepository.existsByInquiryIdAndStateIn(inquiry.getId(), CONSUMED_INQUIRY_STATES)) {
            throw new BusinessConflictException(
                    "INQUIRY_ALREADY_CONSUMED",
                    "Bill inquiry has already been used for a payment; please create a new inquiry"
            );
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
            payment.setFailureReason(truncate(limitBreach, MAX_FAILURE_REASON_LENGTH));
            payment = transitionPayment(payment, PaymentStatus.REJECTED, limitBreach, null);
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
            payment.setFailureReason(truncate(reason, MAX_FAILURE_REASON_LENGTH));
            payment = transitionPayment(payment, PaymentStatus.REJECTED, reason, null);
            idempotencyRecord.setOriginalResult(REJECTED_FUNDS_PREFIX + reason);
            idempotencyRecordRepository.save(idempotencyRecord);
            return new PreparedPaymentContext(payment, idempotencyRecord, biller, profile, null, reason);
        }

        payment = transitionPayment(payment, PaymentStatus.FUNDS_HELD, "Funds reserved in customer wallet", null);
        payment = transitionPayment(
                payment, PaymentStatus.SENT_TO_BILLER, "Dispatching payment to " + biller.getCode(), null
        );
        return new PreparedPaymentContext(payment, idempotencyRecord, biller, profile, null, null);
    }

    private BillerPaymentResponse dispatchToBillerSafely(PreparedPaymentContext prepared) {
        String billerCode = prepared.biller().getCode();
        String paymentRef = prepared.payment().getReference();
        try {
            return billerGatewayService.pay(new BillerPaymentRequest(
                    billerCode,
                    paymentRef,
                    prepared.payment().getBillAmount(),
                    "EGP",
                    prepared.payment().getInputValues()
            ));
        } catch (RuntimeException ex) {
            log.error("Unexpected biller dispatch exception for ref={} biller={}: {}",
                    paymentRef, billerCode, ex.getMessage(), ex);
            return new BillerPaymentResponse(
                    billerCode,
                    paymentRef,
                    null,
                    BillerResult.TIMEOUT,
                    "Unexpected biller dispatch error; payment outcome is pending verification",
                    "DISPATCH_ERROR",
                    null,
                    clock.instant()
            );
        }
    }

    private PaymentResponse finalizeBillerDispatch(
            PreparedPaymentContext ctx,
            BillerPaymentResponse billerResponse
    ) {
        // Reload managed JPA entities in this transaction so @Version and any concurrent callback state are fresh
        Payment payment = reloadManagedPayment(ctx.payment());
        IdempotencyRecord idempotencyRecord = reloadManagedIdempotencyRecord(ctx.idempotencyRecord());

        if (payment.getState().isTerminal()) {
            log.info("Payment ref={} already reached terminal state={} before dispatch returned",
                    payment.getReference(), payment.getState());
            return snapshotAndReturn(idempotencyRecord, payment);
        }

        BillerResult result = (billerResponse != null && billerResponse.result() != null)
                ? billerResponse.result()
                : BillerResult.TIMEOUT;
        String maskedRaw = (billerResponse != null)
                ? SensitiveDataMasker.mask(billerResponse.sanitizedRawResponse())
                : null;
        String billerRef = (billerResponse != null) ? billerResponse.billerReference() : null;
        String rawFailureReason = (billerResponse != null) ? billerResponse.failureReason() : null;

        if (billerRef != null && !billerRef.isBlank()) {
            payment.setBillerReference(truncate(billerRef, MAX_BILLER_REF_LENGTH));
        }
        if (maskedRaw != null) {
            payment.setLastBillerResponse(maskedRaw);
        }

        if (result == BillerResult.SUCCESS) {
            payment = completePayment(
                    payment,
                    ctx.profile(),
                    ctx.biller().getName(),
                    "Payment confirmed by " + ctx.biller().getCode(),
                    maskedRaw
            );
        } else if (result == BillerResult.FAILED) {
            String failReason = (rawFailureReason != null && !rawFailureReason.isBlank())
                    ? rawFailureReason
                    : "Payment rejected by " + ctx.biller().getName();
            payment = failAndRefundPayment(payment, ctx.profile(), ctx.biller().getName(), failReason, maskedRaw);
        } else if (result == BillerResult.TIMEOUT) {
            payment = markPaymentUnknown(
                    payment, ctx.profile(), ctx.biller().getName(), rawFailureReason, maskedRaw
            );
        } else {
            // BillerResult.ACCEPTED (TopUpNet async) -> remain in SENT_TO_BILLER with funds held awaiting callback
            payment = paymentRepository.save(payment);
        }

        return snapshotAndReturn(idempotencyRecord, payment);
    }

    private PaymentResponse snapshotAndReturn(IdempotencyRecord idempotencyRecord, Payment payment) {
        PaymentResponse response = PaymentResponse.from(payment);
        idempotencyRecord.setOriginalResult(objectMapper.writeValueAsString(response));
        idempotencyRecordRepository.save(idempotencyRecord);
        return response;
    }

    private Payment reloadManagedPayment(Payment detached) {
        if (detached.getId() == null) {
            return detached;
        }
        return paymentRepository.findById(detached.getId()).orElse(detached);
    }

    private IdempotencyRecord reloadManagedIdempotencyRecord(IdempotencyRecord detached) {
        if (detached.getId() == null) {
            return detached;
        }
        return idempotencyRecordRepository.findById(detached.getId()).orElse(detached);
    }

    private Payment transitionPayment(
            Payment payment,
            PaymentStatus targetState,
            String reason,
            String sanitizedBillerResponse
    ) {
        Payment updated = (sanitizedBillerResponse != null)
                ? paymentTransitionService.transition(payment, targetState, reason, sanitizedBillerResponse)
                : paymentTransitionService.transition(payment, targetState, reason);
        return updated != null ? updated : payment;
    }

    private Payment completePayment(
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
        Payment updated = transitionPayment(payment, PaymentStatus.COMPLETED, reason, sanitizedBillerResponse);

        domainEventPublisher.publish(new PaymentCompletedEvent(
                updated.getReference(),
                updated.getCustomerId(),
                profile.phoneNumber(),
                billerName,
                updated.getBillAmount(),
                updated.getServiceFee(),
                updated.getTotalAmount(),
                null,
                profile.preferredLanguage()
        ));
        return updated;
    }

    private Payment failAndRefundPayment(
            Payment payment,
            CustomerProfileDto profile,
            String billerName,
            String failureReason,
            String sanitizedBillerResponse
    ) {
        String safeReason = truncate(failureReason, MAX_FAILURE_REASON_LENGTH);
        payment.setFailureReason(safeReason);
        payment.setNextRetryAt(null);
        Payment failed = transitionPayment(payment, PaymentStatus.FAILED, safeReason, sanitizedBillerResponse);

        walletService.releaseHold(
                failed.getFundingWalletId(),
                failed.getId(),
                failed.getCustomerId(),
                failed.getTotalAmount(),
                "Release hold after failed payment " + failed.getReference()
        );
        Payment refunded = transitionPayment(
                failed, PaymentStatus.REFUNDED, "Held funds released back to customer wallet", null
        );

        domainEventPublisher.publish(new PaymentFailedEvent(
                refunded.getReference(),
                refunded.getCustomerId(),
                profile.phoneNumber(),
                billerName,
                refunded.getBillAmount(),
                refunded.getServiceFee(),
                refunded.getTotalAmount(),
                safeReason,
                profile.preferredLanguage()
        ));
        return refunded;
    }

    private Payment markPaymentUnknown(
            Payment payment,
            CustomerProfileDto profile,
            String billerName,
            String timeoutReason,
            String sanitizedBillerResponse
    ) {
        Instant unknownAt = clock.instant();
        List<Integer> retryMinutes = configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES);
        Instant firstRetryAt = (retryMinutes != null && !retryMinutes.isEmpty())
                ? unknownAt.plus(Duration.ofMinutes(retryMinutes.getFirst()))
                : null;
        String reason = truncate(
                (timeoutReason != null && !timeoutReason.isBlank())
                        ? timeoutReason
                        : "Biller timed out; payment outcome is pending verification",
                MAX_FAILURE_REASON_LENGTH
        );

        payment.setFailureReason(reason);
        payment.setUnknownSince(unknownAt);
        payment.setUnknownRetryCount(0);
        payment.setNextRetryAt(firstRetryAt);
        Payment unknown = transitionPayment(payment, PaymentStatus.UNKNOWN, reason, sanitizedBillerResponse);

        domainEventPublisher.publish(new PaymentUnknownEvent(
                unknown.getReference(),
                unknown.getCustomerId(),
                profile.phoneNumber(),
                billerName,
                unknown.getBillAmount(),
                unknown.getServiceFee(),
                unknown.getTotalAmount(),
                reason,
                profile.preferredLanguage()
        ));
        return unknown;
    }

    private Instant resolveUnknownAnchor(Payment payment, List<Integer> retryOffsets) {
        if (payment.getUnknownSince() != null) {
            return payment.getUnknownSince();
        }
        Instant anchor;
        if (payment.getUnknownRetryCount() == 0
                && payment.getNextRetryAt() != null
                && retryOffsets != null
                && !retryOffsets.isEmpty()) {
            anchor = payment.getNextRetryAt().minus(Duration.ofMinutes(retryOffsets.getFirst()));
        } else if (payment.getCreatedAt() != null) {
            anchor = payment.getCreatedAt();
        } else {
            anchor = clock.instant();
        }
        payment.setUnknownSince(anchor);
        return anchor;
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
            BigDecimal serviceMinAmount,
            BigDecimal serviceMaxAmount
    ) {
        if (billerInquiry != null && billerInquiry.amountDue() != null) {
            BigDecimal due = billerInquiry.amountDue().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            if (due.compareTo(BigDecimal.ZERO) <= 0) {
                throw new InvalidRequestException("No payable balance due for this bill");
            }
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
        if (serviceMinAmount != null && scaled.compareTo(serviceMinAmount) < 0) {
            throw new InvalidRequestException("Amount is below service minimum of " + serviceMinAmount + " EGP");
        }
        if (serviceMaxAmount != null && scaled.compareTo(serviceMaxAmount) > 0) {
            throw new InvalidRequestException("Amount exceeds service maximum of " + serviceMaxAmount + " EGP");
        }
        return scaled;
    }

    private BigDecimal validateMoneyScale(BigDecimal value, String label) {
        if (value.stripTrailingZeros().scale() > MONEY_SCALE) {
            throw new InvalidRequestException(label + " must have at most 2 decimal places");
        }
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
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

    private KeyLock acquireIdempotencyLock(String key) {
        return idempotencyLocks.compute(key, (k, existing) -> {
            KeyLock lock = (existing != null) ? existing : new KeyLock();
            lock.waiters.incrementAndGet();
            return lock;
        });
    }

    private void releaseIdempotencyLock(String key, KeyLock lock) {
        idempotencyLocks.computeIfPresent(key, (k, existing) -> {
            if (existing == lock && existing.waiters.decrementAndGet() == 0) {
                return null;
            }
            return existing;
        });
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

    private static final class KeyLock {
        private final AtomicInteger waiters = new AtomicInteger(0);
    }

    private record ValidatedInquiryContext(
            Long billerId,
            String billerCode,
            String billerName,
            Long serviceId,
            String serviceName,
            BigDecimal minAmount,
            BigDecimal maxAmount
    ) {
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
