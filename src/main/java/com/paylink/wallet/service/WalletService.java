package com.paylink.wallet.service;

import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.InsufficientFundsException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.AuditService;
import com.paylink.common.service.ConfigurationService;
import com.paylink.wallet.dto.AccountBlockStatusResponse;
import com.paylink.wallet.dto.AccountProfileResponse;
import com.paylink.wallet.dto.AgentCashTopUpRequest;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.CustomerProfileDto;
import com.paylink.wallet.dto.LedgerEntryResponse;
import com.paylink.wallet.dto.PagedTransactionHistoryResponse;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.dto.WalletBalanceDto;
import com.paylink.wallet.exception.CardAuthorizationException;
import com.paylink.wallet.model.Account;
import com.paylink.wallet.model.AccountStatus;
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.model.LedgerEntry;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.TopUpMethod;
import com.paylink.wallet.model.TransactionType;
import com.paylink.wallet.model.VerificationLevel;
import com.paylink.wallet.model.Wallet;
import com.paylink.wallet.model.WalletType;
import com.paylink.wallet.repository.AccountRepository;
import com.paylink.wallet.repository.LedgerEntryRepository;
import com.paylink.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class WalletService {

    private static final int MONEY_SCALE = 2;
    private static final int MAX_HISTORY_PAGE_SIZE = 100;
    private static final Instant MAX_HISTORY_INSTANT = Instant.parse("9999-12-31T23:59:59Z");
    private static final String AUDIT_ENTITY_WALLET = "WALLET";
    private static final String AUDIT_ENTITY_ACCOUNT = "ACCOUNT";

    private final AccountRepository accountRepository;
    private final WalletRepository walletRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final AuditService auditService;
    private final ConfigurationService configurationService;

    /**
     * Registers a new basic customer account and creates its paired EGP customer wallet.
     *
     * @param fullName     customer full name
     * @param phoneNumber  validated Egyptian mobile phone number
     * @param email        unique customer email address
     * @param passwordHash BCrypt password hash
     * @param language     preferred notification language
     * @return the persisted {@link Customer} entity
     */
    @Transactional
    public Customer createCustomerAccount(String fullName, String phoneNumber, String email,
                                          String passwordHash, PreferredLanguage language) {
        Customer customer = Customer.builder()
                .role(Role.CUSTOMER)
                .fullName(fullName)
                .phoneNumber(phoneNumber)
                .email(email)
                .passwordHash(passwordHash)
                .preferredLanguage(language)
                .verificationLevel(VerificationLevel.BASIC)
                .build();
        customer = accountRepository.save(customer);

        Wallet wallet = Wallet.builder()
                .userId(customer.getId())
                .walletType(WalletType.CUSTOMER)
                .build();
        walletRepository.save(wallet);

        return customer;
    }

    /**
     * Computes the current available and held balances of a wallet from its immutable ledger.
     *
     * @param walletId target wallet identifier
     * @return read-only {@link WalletBalanceDto} with scale-2 balances
     * @throws ResourceNotFoundException if the wallet does not exist
     */
    @Transactional(readOnly = true)
    public WalletBalanceDto getBalance(Long walletId) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));
        return toBalanceDto(wallet);
    }

    /**
     * Reserves funds for an in-progress payment by posting a balancing pair of {@link TransactionType#HOLD}
     * ledger entries ({@code -totalAmount} AVAILABLE, {@code +totalAmount} HELD) and recording an audit entry.
     *
     * @param walletId          funding wallet identifier
     * @param paymentId         associated payment identifier
     * @param performedByUserId acting user identifier
     * @param totalAmount       positive amount to reserve (scale 2)
     * @param reason            human-readable reason for the ledger and audit log
     * @throws InvalidRequestException    if {@code totalAmount} is null or non-positive
     * @throws ResourceNotFoundException  if the wallet does not exist
     * @throws InsufficientFundsException if the wallet's available balance is below {@code totalAmount}
     */
    @Transactional
    public void holdFunds(Long walletId, Long paymentId, Long performedByUserId,
                          BigDecimal totalAmount, String reason) {
        BigDecimal amount = validatePositiveAmount(totalAmount, "Hold amount");
        Wallet wallet = lockWallet(walletId);
        BigDecimal available = requireSufficientAvailable(wallet.getId(), amount);

        postPair(
                buildLedgerEntry(wallet.getId(), paymentId, performedByUserId,
                        TransactionType.HOLD, BalanceBucket.AVAILABLE, amount.negate(), reason),
                buildLedgerEntry(wallet.getId(), paymentId, performedByUserId,
                        TransactionType.HOLD, BalanceBucket.HELD, amount, reason)
        );

        recordWalletAudit(
                performedByUserId,
                "WALLET_HOLD",
                wallet.getId(),
                auditMap("availableBalance", available),
                auditMap("availableBalance", available.subtract(amount),
                        "heldAmount", amount,
                        "paymentId", paymentId),
                reason
        );
    }

    /**
     * Finalizes previously held funds by posting {@code -totalAmount} HELD ({@link TransactionType#CHARGE})
     * on the funding wallet, crediting {@code +serviceFee} AVAILABLE ({@link TransactionType#FEE_INCOME})
     * on the single PLATFORM wallet, and recording an audit entry in the same transaction.
     *
     * @param walletId          funding wallet identifier
     * @param paymentId         associated payment identifier
     * @param performedByUserId acting user identifier
     * @param totalAmount       positive total held amount to capture (scale 2)
     * @param serviceFee        non-negative PayLink service fee portion (scale 2, {@code <= totalAmount})
     * @param reason            human-readable reason for the ledger and audit log
     * @throws InvalidRequestException    if amounts are invalid or {@code serviceFee > totalAmount}
     * @throws ResourceNotFoundException  if the funding or PLATFORM wallet does not exist
     * @throws InsufficientFundsException if held balance is below {@code totalAmount} (OQ-19)
     */
    @Transactional
    public void captureHold(Long walletId, Long paymentId, Long performedByUserId,
                            BigDecimal totalAmount, BigDecimal serviceFee, String reason) {
        BigDecimal amount = validatePositiveAmount(totalAmount, "Capture amount");
        BigDecimal fee = validateNonNegativeAmount(serviceFee, "Service fee");
        if (fee.compareTo(amount) > 0) {
            throw new InvalidRequestException("Service fee cannot exceed total capture amount");
        }

        Wallet wallet = lockWallet(walletId);
        BigDecimal held = requireSufficientHeld(wallet.getId(), amount);
        Wallet platformWallet = lockPlatformWallet();

        postPair(
                buildLedgerEntry(wallet.getId(), paymentId, performedByUserId,
                        TransactionType.CHARGE, BalanceBucket.HELD, amount.negate(), reason),
                buildLedgerEntry(platformWallet.getId(), paymentId, performedByUserId,
                        TransactionType.FEE_INCOME, BalanceBucket.AVAILABLE, fee, reason)
        );

        recordWalletAudit(
                performedByUserId,
                "WALLET_CAPTURE",
                wallet.getId(),
                auditMap("heldBalance", held),
                auditMap("heldBalance", held.subtract(amount),
                        "capturedAmount", amount,
                        "feeIncome", fee,
                        "paymentId", paymentId),
                reason
        );
    }

    /**
     * Alias delegating to {@link #captureHold(Long, Long, Long, BigDecimal, BigDecimal, String)}.
     *
     * @param walletId          funding wallet identifier
     * @param paymentId         associated payment identifier
     * @param performedByUserId acting user identifier
     * @param totalAmount       positive total held amount to capture
     * @param serviceFee        non-negative PayLink service fee portion
     * @param reason            human-readable reason for the ledger and audit log
     */
    @Transactional
    public void captureFunds(Long walletId, Long paymentId, Long performedByUserId,
                             BigDecimal totalAmount, BigDecimal serviceFee, String reason) {
        captureHold(walletId, paymentId, performedByUserId, totalAmount, serviceFee, reason);
    }

    /**
     * Releases previously held funds back to available balance by posting a balancing pair of
     * {@link TransactionType#RELEASE} entries ({@code -totalAmount} HELD, {@code +totalAmount} AVAILABLE)
     * and recording an audit entry in the same transaction.
     *
     * @param walletId          funding wallet identifier
     * @param paymentId         associated payment identifier
     * @param performedByUserId acting user identifier
     * @param totalAmount       positive held amount to release (scale 2)
     * @param reason            human-readable reason for the ledger and audit log
     * @throws InvalidRequestException    if {@code totalAmount} is null or non-positive
     * @throws ResourceNotFoundException  if the wallet does not exist
     * @throws InsufficientFundsException if held balance is below {@code totalAmount} (OQ-19)
     */
    @Transactional
    public void releaseHold(Long walletId, Long paymentId, Long performedByUserId,
                            BigDecimal totalAmount, String reason) {
        BigDecimal amount = validatePositiveAmount(totalAmount, "Release amount");
        Wallet wallet = lockWallet(walletId);
        BigDecimal held = requireSufficientHeld(wallet.getId(), amount);

        postPair(
                buildLedgerEntry(wallet.getId(), paymentId, performedByUserId,
                        TransactionType.RELEASE, BalanceBucket.HELD, amount.negate(), reason),
                buildLedgerEntry(wallet.getId(), paymentId, performedByUserId,
                        TransactionType.RELEASE, BalanceBucket.AVAILABLE, amount, reason)
        );

        recordWalletAudit(
                performedByUserId,
                "WALLET_RELEASE",
                wallet.getId(),
                auditMap("heldBalance", held),
                auditMap("heldBalance", held.subtract(amount),
                        "releasedAmount", amount,
                        "paymentId", paymentId),
                reason
        );
    }

    /**
     * Alias delegating to {@link #releaseHold(Long, Long, Long, BigDecimal, String)}.
     *
     * @param walletId          funding wallet identifier
     * @param paymentId         associated payment identifier
     * @param performedByUserId acting user identifier
     * @param totalAmount       positive held amount to release
     * @param reason            human-readable reason for the ledger and audit log
     */
    @Transactional
    public void releaseFunds(Long walletId, Long paymentId, Long performedByUserId,
                             BigDecimal totalAmount, String reason) {
        releaseHold(walletId, paymentId, performedByUserId, totalAmount, reason);
    }

    /**
     * Returns all immutable ledger entries associated with a payment in chronological order.
     *
     * @param paymentId payment identifier
     * @return ordered list of {@link LedgerEntry} rows
     */
    @Transactional(readOnly = true)
    public List<LedgerEntry> getLedgerEntriesByPaymentId(Long paymentId) {
        return ledgerEntryRepository.findByPaymentIdOrderByCreatedAtAsc(paymentId);
    }

    /**
     * Provides a read-only customer profile snapshot for cross-module callers without exposing
     * JPA entities or sensitive credentials.
     *
     * @param userId customer account identifier
     * @return read-only {@link CustomerProfileDto}
     * @throws ResourceNotFoundException if the customer account or wallet does not exist
     */
    @Transactional(readOnly = true)
    public CustomerProfileDto getCustomerProfile(Long userId) {
        Account account = accountRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found: " + userId));
        if (!(account instanceof Customer customer)) {
            throw new ResourceNotFoundException("Customer not found: " + userId);
        }
        Wallet wallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for user: " + userId));
        return new CustomerProfileDto(
                customer.getId(),
                wallet.getId(),
                customer.getFullName(),
                customer.getPhoneNumber(),
                customer.getEmail(),
                customer.getPreferredLanguage(),
                customer.getStatus(),
                customer.getVerificationLevel(),
                customer.isManuallyBlocked(),
                customer.getBlockedUntil()
        );
    }

    /**
     * Returns the authenticated user's profile, including customer verification level and
     * dynamically configured daily payment limit (US-01 Scenario 2).
     *
     * @param userId authenticated account identifier
     * @return {@link AccountProfileResponse} for the account
     * @throws ResourceNotFoundException if the account does not exist
     */
    @Transactional(readOnly = true)
    public AccountProfileResponse getAccountProfile(Long userId) {
        Account account = accountRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Account not found: " + userId));
        Long walletId = walletRepository.findByUserId(userId)
                .map(Wallet::getId)
                .orElse(null);

        VerificationLevel verificationLevel = null;
        BigDecimal dailyLimit = null;
        if (account instanceof Customer customer) {
            verificationLevel = customer.getVerificationLevel();
            dailyLimit = resolveDailyLimit(customer);
        }

        return new AccountProfileResponse(
                account.getId(),
                account.getFullName(),
                account.getPhoneNumber(),
                account.getEmail(),
                account.getRole(),
                account.getPreferredLanguage(),
                account.getStatus(),
                verificationLevel,
                dailyLimit,
                walletId,
                account.getCreatedAt()
        );
    }

    /**
     * Computes available and held balances for the wallet owned by {@code userId}.
     *
     * @param userId wallet owner identifier
     * @return read-only {@link WalletBalanceDto} with scale-2 EGP balances
     * @throws ResourceNotFoundException if the wallet does not exist
     */
    @Transactional(readOnly = true)
    public WalletBalanceDto getBalanceByUserId(Long userId) {
        Wallet wallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for user: " + userId));
        return toBalanceDto(wallet);
    }

    /**
     * Returns a customer's wallet balance when requested by the wallet owner or Support (read-only).
     * Cross-customer access attempts fail with {@link AccessDeniedException} (US-03 Scenario 4, OQ-12).
     *
     * @param targetCustomerId target customer account identifier
     * @param actorUserId      authenticated caller identifier
     * @param actorRole        authenticated caller role
     * @return read-only {@link WalletBalanceDto}
     * @throws AccessDeniedException     if a customer requests another customer's wallet or role is unauthorized
     * @throws ResourceNotFoundException if the target customer wallet does not exist
     */
    @Transactional(readOnly = true)
    public WalletBalanceDto getBalanceForActor(Long targetCustomerId, Long actorUserId, Role actorRole) {
        if (actorRole == Role.CUSTOMER) {
            if (!targetCustomerId.equals(actorUserId)) {
                throw new AccessDeniedException("Customers can only view their own wallet");
            }
        } else if (actorRole != Role.SUPPORT) {
            throw new AccessDeniedException("You do not have permission to view this wallet");
        }
        return getBalanceByUserId(targetCustomerId);
    }

    /**
     * Returns reverse-chronological paginated ledger entries ({@code created_at DESC, id DESC})
     * for the authenticated customer's wallet, optionally filtered by entry type and date range (OQ-09/10).
     *
     * @param userId    customer account identifier
     * @param entryType optional ledger transaction type filter
     * @param from      optional inclusive lower timestamp bound
     * @param to        optional inclusive upper timestamp bound
     * @param page      zero-based page index
     * @param size      page size in {@code [1, 100]}
     * @return {@link PagedTransactionHistoryResponse}
     */
    @Transactional(readOnly = true)
    public PagedTransactionHistoryResponse getTransactionHistory(
            Long userId,
            TransactionType entryType,
            Instant from,
            Instant to,
            int page,
            int size
    ) {
        validateHistoryParams(page, size, from, to);

        Wallet wallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for user: " + userId));

        Page<LedgerEntry> resultPage = resolveHistoryPage(
                wallet.getId(), entryType, from, to, PageRequest.of(page, size)
        );
        List<LedgerEntryResponse> items = resultPage.getContent().stream()
                .map(LedgerEntryResponse::from)
                .toList();

        return new PagedTransactionHistoryResponse(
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
     * Credits a customer's wallet via simulated card authorization after verifying configured
     * {@code [TOPUP_MIN_AMOUNT, TOPUP_MAX_AMOUNT]} bounds and recording an immutable ledger entry
     * and audit entry in the same transaction (FR-3).
     *
     * @param userId  authenticated customer identifier
     * @param request validated card top-up payload
     * @return {@link TopUpResponse} containing the new balances
     */
    @Transactional
    public TopUpResponse topUpByCard(Long userId, CardTopUpRequest request) {
        if (request == null) {
            throw new InvalidRequestException("Top-up request is required");
        }
        accountRepository.findById(userId).ifPresent(account -> {
            if (account.isEffectivelyBlocked(Instant.now())) {
                throw new AccessDeniedException("Account is currently blocked from topping up");
            }
        });
        BigDecimal amount = validateTopUpAmount(request.amount());
        String sanitizedCard = validateAndAuthorizeCard(request);

        Wallet wallet = lockWalletByUserId(userId, "Wallet not found for user: " + userId);
        String reason = "Card top-up ending in " + maskCardLast4(sanitizedCard);

        return creditTopUp(
                wallet,
                userId,
                TopUpMethod.CARD,
                amount,
                "WALLET_TOP_UP_CARD",
                reason,
                null
        );
    }

    /**
     * Credits a target customer's wallet via an authorized Agent cash deposit after verifying
     * configured {@code [TOPUP_MIN_AMOUNT, TOPUP_MAX_AMOUNT]} bounds and recording an immutable
     * ledger entry ({@code performedByUserId = agentId}) and audit entry (FR-3).
     *
     * @param agentId    authenticated agent identifier
     * @param customerId target customer identifier
     * @param request    validated cash top-up payload
     * @return {@link TopUpResponse} containing the customer's updated balances
     */
    @Transactional
    public TopUpResponse topUpByAgentCash(Long agentId, Long customerId, AgentCashTopUpRequest request) {
        if (request == null) {
            throw new InvalidRequestException("Top-up request is required");
        }
        BigDecimal amount = validateTopUpAmount(request.amount());

        Account targetAccount = accountRepository.findById(customerId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found: " + customerId));
        if (!(targetAccount instanceof Customer)) {
            throw new ResourceNotFoundException("Customer not found: " + customerId);
        }
        if (targetAccount.isEffectivelyBlocked(Instant.now())) {
            throw new AccessDeniedException("Customer account is currently blocked from top-ups");
        }

        Wallet wallet = lockWalletByUserId(customerId, "Wallet not found for customer: " + customerId);
        String reason = (request.reason() != null && !request.reason().isBlank())
                ? request.reason().trim()
                : "Agent cash deposit by agent " + agentId;

        return creditTopUp(
                wallet,
                agentId,
                TopUpMethod.AGENT_CASH,
                amount,
                "WALLET_TOP_UP_AGENT_CASH",
                reason,
                customerId
        );
    }

    /**
     * Manually blocks a customer account until explicitly unblocked by Support/Admin (FR-21).
     * Preserves wallet balances and in-flight payments untouched and records an immutable audit entry.
     *
     * @param customerId  target customer identifier
     * @param actorUserId Support or Admin user identifier performing the block
     * @param reason      mandatory audit reason
     * @return updated {@link AccountBlockStatusResponse}
     */
    @Transactional
    public AccountBlockStatusResponse blockCustomerAccount(Long customerId, Long actorUserId, String reason) {
        String normalizedReason = validateAuditReason(reason);
        Customer customer = loadCustomerAccount(customerId);
        if (customer.isManuallyBlocked() || customer.getStatus() == AccountStatus.BLOCKED) {
            throw new BusinessConflictException("ACCOUNT_ALREADY_BLOCKED", "Account is already blocked");
        }

        Map<String, Object> oldValue = buildAccountBlockSnapshot(customer);
        customer.setStatus(AccountStatus.BLOCKED);
        customer.setManuallyBlocked(true);
        accountRepository.save(customer);

        Map<String, Object> newValue = buildAccountBlockSnapshot(customer);
        auditService.record(
                actorUserId,
                "ACCOUNT_BLOCKED",
                AUDIT_ENTITY_ACCOUNT,
                customer.getId(),
                oldValue,
                newValue,
                normalizedReason
        );

        return toAccountBlockResponse(customer, "BLOCKED", normalizedReason, actorUserId, Instant.now());
    }

    /**
     * Unblocks a customer account, clearing both manual blocks and any active velocity lock (FR-21),
     * and records an immutable audit entry.
     *
     * @param customerId  target customer identifier
     * @param actorUserId Support or Admin user identifier performing the unblock
     * @param reason      mandatory audit reason
     * @return updated {@link AccountBlockStatusResponse}
     */
    @Transactional
    public AccountBlockStatusResponse unblockCustomerAccount(Long customerId, Long actorUserId, String reason) {
        String normalizedReason = validateAuditReason(reason);
        Customer customer = loadCustomerAccount(customerId);
        Instant now = Instant.now();
        if (!customer.isEffectivelyBlocked(now)) {
            throw new BusinessConflictException("ACCOUNT_NOT_BLOCKED", "Account is not currently blocked");
        }

        Map<String, Object> oldValue = buildAccountBlockSnapshot(customer);
        customer.setStatus(AccountStatus.ACTIVE);
        customer.setManuallyBlocked(false);
        customer.setBlockedUntil(null);
        accountRepository.save(customer);

        Map<String, Object> newValue = buildAccountBlockSnapshot(customer);
        auditService.record(
                actorUserId,
                "ACCOUNT_UNBLOCKED",
                AUDIT_ENTITY_ACCOUNT,
                customer.getId(),
                oldValue,
                newValue,
                normalizedReason
        );

        return toAccountBlockResponse(customer, "UNBLOCKED", normalizedReason, actorUserId, now);
    }

    private Customer loadCustomerAccount(Long customerId) {
        Account account = accountRepository.findById(customerId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found: " + customerId));
        if (!(account instanceof Customer customer)) {
            throw new ResourceNotFoundException("Customer not found: " + customerId);
        }
        return customer;
    }

    private String validateAuditReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidRequestException("Audit reason is required");
        }
        String trimmed = reason.trim();
        if (trimmed.length() > 500) {
            throw new InvalidRequestException("Audit reason must not exceed 500 characters");
        }
        return trimmed;
    }

    private Map<String, Object> buildAccountBlockSnapshot(Customer customer) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("status", customer.getStatus().name());
        snapshot.put("manuallyBlocked", customer.isManuallyBlocked());
        snapshot.put("blockedUntil", customer.getBlockedUntil() != null ? customer.getBlockedUntil().toString() : null);
        return snapshot;
    }

    private AccountBlockStatusResponse toAccountBlockResponse(
            Customer customer,
            String action,
            String reason,
            Long actorUserId,
            Instant updatedAt
    ) {
        return new AccountBlockStatusResponse(
                customer.getId(),
                customer.getFullName(),
                customer.getPhoneNumber(),
                customer.getStatus(),
                customer.isManuallyBlocked(),
                customer.getBlockedUntil(),
                action,
                reason,
                actorUserId,
                updatedAt
        );
    }

    private Wallet lockWallet(Long walletId) {
        return walletRepository.findByIdForUpdate(walletId)
                .or(() -> walletRepository.findById(walletId))
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));
    }

    private Wallet lockWalletByUserId(Long userId, String notFoundMessage) {
        return walletRepository.findByUserIdForUpdate(userId)
                .or(() -> walletRepository.findByUserId(userId))
                .orElseThrow(() -> new ResourceNotFoundException(notFoundMessage));
    }

    private WalletBalanceDto toBalanceDto(Wallet wallet) {
        BigDecimal available = sumBucket(wallet.getId(), BalanceBucket.AVAILABLE);
        BigDecimal held = sumBucket(wallet.getId(), BalanceBucket.HELD);
        return new WalletBalanceDto(
                wallet.getId(),
                wallet.getUserId(),
                wallet.getWalletType(),
                wallet.getCurrency(),
                available,
                held
        );
    }

    private BigDecimal resolveDailyLimit(Customer customer) {
        String limitKey = (customer.getVerificationLevel() == VerificationLevel.VERIFIED)
                ? ConfigurationService.DAILY_LIMIT_VERIFIED
                : ConfigurationService.DAILY_LIMIT_BASIC;
        return configurationService.getDecimal(limitKey).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private void validateHistoryParams(int page, int size, Instant from, Instant to) {
        if (page < 0) {
            throw new InvalidRequestException("Page index must not be negative");
        }
        if (size < 1 || size > MAX_HISTORY_PAGE_SIZE) {
            throw new InvalidRequestException("Page size must be between 1 and " + MAX_HISTORY_PAGE_SIZE);
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new InvalidRequestException("'from' timestamp must not be after 'to' timestamp");
        }
    }

    private Page<LedgerEntry> resolveHistoryPage(
            Long walletId,
            TransactionType entryType,
            Instant from,
            Instant to,
            Pageable pageable
    ) {
        boolean hasDateRange = from != null || to != null;
        Instant effectiveFrom = (from != null) ? from : Instant.EPOCH;
        Instant effectiveTo = (to != null) ? to : MAX_HISTORY_INSTANT;

        if (entryType != null && hasDateRange) {
            return ledgerEntryRepository.findHistoryByEntryTypeAndDateRange(
                    walletId, entryType, effectiveFrom, effectiveTo, pageable
            );
        }
        if (entryType != null) {
            return ledgerEntryRepository.findHistoryByEntryType(walletId, entryType, pageable);
        }
        if (hasDateRange) {
            return ledgerEntryRepository.findHistoryByDateRange(
                    walletId, effectiveFrom, effectiveTo, pageable
            );
        }
        return ledgerEntryRepository.findHistory(walletId, pageable);
    }

    private BigDecimal validateTopUpAmount(BigDecimal rawAmount) {
        if (rawAmount == null) {
            throw new InvalidRequestException("Top-up amount is required");
        }
        if (rawAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException("Top-up amount must be greater than zero");
        }
        if (rawAmount.stripTrailingZeros().scale() > MONEY_SCALE) {
            throw new InvalidRequestException("Top-up amount must have at most 2 decimal places");
        }
        BigDecimal amount = rawAmount.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal minAmount = configurationService.getDecimal(ConfigurationService.TOPUP_MIN_AMOUNT)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal maxAmount = configurationService.getDecimal(ConfigurationService.TOPUP_MAX_AMOUNT)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (amount.compareTo(minAmount) < 0 || amount.compareTo(maxAmount) > 0) {
            throw new InvalidRequestException(
                    "Top-up amount must be between " + minAmount + " and " + maxAmount + " EGP"
            );
        }
        return amount;
    }

    private String validateAndAuthorizeCard(CardTopUpRequest request) {
        if (request.cardNumber() == null || request.cardNumber().isBlank()) {
            throw new InvalidRequestException("Card number is required");
        }
        String sanitizedCard = request.cardNumber().trim();
        if (Boolean.TRUE.equals(request.simulateFailure()) || sanitizedCard.endsWith("0000")) {
            throw new CardAuthorizationException("Card authorization declined by issuer");
        }
        return sanitizedCard;
    }

    private String maskCardLast4(String cardNumber) {
        String last4 = cardNumber.length() >= 4
                ? cardNumber.substring(cardNumber.length() - 4)
                : cardNumber;
        return "****" + last4;
    }

    private TopUpResponse creditTopUp(
            Wallet wallet,
            Long performedByUserId,
            TopUpMethod method,
            BigDecimal amount,
            String auditAction,
            String reason,
            Long targetCustomerId
    ) {
        BigDecimal previousAvailable = sumBucket(wallet.getId(), BalanceBucket.AVAILABLE);

        LedgerEntry entry = LedgerEntry.builder()
                .walletId(wallet.getId())
                .performedByUserId(performedByUserId)
                .entryType(TransactionType.TOP_UP)
                .balanceType(BalanceBucket.AVAILABLE)
                .topupMethod(method)
                .amount(amount)
                .reason(reason)
                .build();
        LedgerEntry saved = ledgerEntryRepository.save(entry);

        BigDecimal newAvailable = sumBucket(wallet.getId(), BalanceBucket.AVAILABLE);
        BigDecimal held = sumBucket(wallet.getId(), BalanceBucket.HELD);

        Map<String, Object> newState = auditMap(
                "availableBalance", newAvailable,
                "topUpAmount", amount,
                "topUpMethod", method.name(),
                "entryId", saved.getId()
        );
        if (targetCustomerId != null) {
            newState.put("customerId", targetCustomerId);
        }

        recordWalletAudit(
                performedByUserId,
                auditAction,
                wallet.getId(),
                auditMap("availableBalance", previousAvailable),
                newState,
                reason
        );

        return new TopUpResponse(
                saved.getId(),
                wallet.getId(),
                amount,
                method,
                newAvailable,
                held,
                wallet.getCurrency(),
                saved.getCreatedAt()
        );
    }

    private Wallet lockPlatformWallet() {
        return walletRepository.findByWalletType(WalletType.PLATFORM)
                .orElseThrow(() -> new ResourceNotFoundException("Platform wallet not found"));
    }

    private BigDecimal requireSufficientAvailable(Long walletId, BigDecimal amount) {
        BigDecimal available = sumBucket(walletId, BalanceBucket.AVAILABLE);
        if (available.compareTo(amount) < 0) {
            throw new InsufficientFundsException(
                    "Insufficient available balance on wallet " + walletId
            );
        }
        return available;
    }

    private BigDecimal requireSufficientHeld(Long walletId, BigDecimal amount) {
        BigDecimal held = sumBucket(walletId, BalanceBucket.HELD);
        if (held.compareTo(amount) < 0) {
            throw new InsufficientFundsException(
                    "Insufficient held balance on wallet " + walletId
            );
        }
        return held;
    }

    private BigDecimal sumBucket(Long walletId, BalanceBucket bucket) {
        BigDecimal sum = ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(walletId, bucket);
        if (sum == null) {
            return BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        }
        return sum.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private BigDecimal validatePositiveAmount(BigDecimal value, String label) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException(label + " must be greater than zero");
        }
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private BigDecimal validateNonNegativeAmount(BigDecimal value, String label) {
        if (value == null || value.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidRequestException(label + " must not be negative");
        }
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private void postPair(LedgerEntry first, LedgerEntry second) {
        ledgerEntryRepository.save(first);
        ledgerEntryRepository.save(second);
    }

    private LedgerEntry buildLedgerEntry(Long walletId, Long paymentId, Long performedByUserId,
                                         TransactionType entryType, BalanceBucket balanceType,
                                         BigDecimal amount, String reason) {
        return LedgerEntry.builder()
                .walletId(walletId)
                .paymentId(paymentId)
                .performedByUserId(performedByUserId)
                .entryType(entryType)
                .balanceType(balanceType)
                .amount(amount)
                .reason(reason)
                .build();
    }

    private void recordWalletAudit(Long performedByUserId, String action, Long walletId,
                                   Map<String, Object> oldValue, Map<String, Object> newValue,
                                   String reason) {
        auditService.record(
                performedByUserId,
                action,
                AUDIT_ENTITY_WALLET,
                walletId,
                oldValue,
                newValue,
                reason
        );
    }

    private Map<String, Object> auditMap(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }
}
