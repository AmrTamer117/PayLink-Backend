package com.paylink.wallet.service;

import com.paylink.common.exception.InsufficientFundsException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.AuditService;
import com.paylink.common.service.ConfigurationService;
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
            String limitKey = (verificationLevel == VerificationLevel.VERIFIED)
                    ? ConfigurationService.DAILY_LIMIT_VERIFIED
                    : ConfigurationService.DAILY_LIMIT_BASIC;
            dailyLimit = configurationService.getDecimal(limitKey).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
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

    @Transactional(readOnly = true)
    public WalletBalanceDto getBalanceByUserId(Long userId) {
        Wallet wallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for user: " + userId));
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

    @Transactional(readOnly = true)
    public PagedTransactionHistoryResponse getTransactionHistory(
            Long userId,
            TransactionType entryType,
            Instant from,
            Instant to,
            int page,
            int size
    ) {
        if (page < 0) {
            throw new InvalidRequestException("Page index must not be negative");
        }
        if (size < 1 || size > MAX_HISTORY_PAGE_SIZE) {
            throw new InvalidRequestException("Page size must be between 1 and " + MAX_HISTORY_PAGE_SIZE);
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new InvalidRequestException("'from' timestamp must not be after 'to' timestamp");
        }

        Wallet wallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for user: " + userId));

        Pageable pageable = PageRequest.of(page, size);
        boolean hasDateRange = from != null || to != null;
        Instant effectiveFrom = (from != null) ? from : Instant.EPOCH;
        Instant effectiveTo = (to != null) ? to : MAX_HISTORY_INSTANT;

        Page<LedgerEntry> resultPage;
        if (entryType != null && hasDateRange) {
            resultPage = ledgerEntryRepository.findHistoryByEntryTypeAndDateRange(
                    wallet.getId(), entryType, effectiveFrom, effectiveTo, pageable
            );
        } else if (entryType != null) {
            resultPage = ledgerEntryRepository.findHistoryByEntryType(wallet.getId(), entryType, pageable);
        } else if (hasDateRange) {
            resultPage = ledgerEntryRepository.findHistoryByDateRange(
                    wallet.getId(), effectiveFrom, effectiveTo, pageable
            );
        } else {
            resultPage = ledgerEntryRepository.findHistory(wallet.getId(), pageable);
        }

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

    @Transactional
    public TopUpResponse topUpByCard(Long userId, CardTopUpRequest request) {
        if (request == null || request.amount() == null) {
            throw new InvalidRequestException("Top-up amount is required");
        }
        if (request.amount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException("Top-up amount must be greater than zero");
        }
        if (request.amount().stripTrailingZeros().scale() > MONEY_SCALE) {
            throw new InvalidRequestException("Top-up amount must have at most 2 decimal places");
        }
        BigDecimal amount = request.amount().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal minAmount = configurationService.getDecimal(ConfigurationService.TOPUP_MIN_AMOUNT)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal maxAmount = configurationService.getDecimal(ConfigurationService.TOPUP_MAX_AMOUNT)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (amount.compareTo(minAmount) < 0 || amount.compareTo(maxAmount) > 0) {
            throw new InvalidRequestException(
                    "Top-up amount must be between " + minAmount + " and " + maxAmount + " EGP"
            );
        }

        if (request.cardNumber() == null || request.cardNumber().isBlank()) {
            throw new InvalidRequestException("Card number is required");
        }
        String sanitizedCard = request.cardNumber().trim();
        if (Boolean.TRUE.equals(request.simulateFailure()) || sanitizedCard.endsWith("0000")) {
            throw new CardAuthorizationException("Card authorization declined by issuer");
        }

        Wallet wallet = walletRepository.findByUserIdForUpdate(userId)
                .or(() -> walletRepository.findByUserId(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for user: " + userId));

        BigDecimal previousAvailable = sumBucket(wallet.getId(), BalanceBucket.AVAILABLE);
        String last4 = sanitizedCard.length() >= 4
                ? sanitizedCard.substring(sanitizedCard.length() - 4)
                : sanitizedCard;
        String reason = "Card top-up ending in ****" + last4;

        LedgerEntry entry = LedgerEntry.builder()
                .walletId(wallet.getId())
                .performedByUserId(userId)
                .entryType(TransactionType.TOP_UP)
                .balanceType(BalanceBucket.AVAILABLE)
                .topupMethod(TopUpMethod.CARD)
                .amount(amount)
                .reason(reason)
                .build();
        LedgerEntry saved = ledgerEntryRepository.save(entry);

        BigDecimal newAvailable = sumBucket(wallet.getId(), BalanceBucket.AVAILABLE);
        BigDecimal held = sumBucket(wallet.getId(), BalanceBucket.HELD);

        recordWalletAudit(
                userId,
                "WALLET_TOP_UP_CARD",
                wallet.getId(),
                auditMap("availableBalance", previousAvailable),
                auditMap("availableBalance", newAvailable,
                        "topUpAmount", amount,
                        "topUpMethod", TopUpMethod.CARD.name(),
                        "entryId", saved.getId()),
                reason
        );

        return new TopUpResponse(
                saved.getId(),
                wallet.getId(),
                amount,
                TopUpMethod.CARD,
                newAvailable,
                held,
                wallet.getCurrency(),
                saved.getCreatedAt()
        );
    }

    @Transactional
    public TopUpResponse topUpByAgentCash(Long agentId, Long customerId, AgentCashTopUpRequest request) {
        if (request == null || request.amount() == null) {
            throw new InvalidRequestException("Top-up amount is required");
        }
        if (request.amount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException("Top-up amount must be greater than zero");
        }
        if (request.amount().stripTrailingZeros().scale() > MONEY_SCALE) {
            throw new InvalidRequestException("Top-up amount must have at most 2 decimal places");
        }
        BigDecimal amount = request.amount().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal minAmount = configurationService.getDecimal(ConfigurationService.TOPUP_MIN_AMOUNT)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal maxAmount = configurationService.getDecimal(ConfigurationService.TOPUP_MAX_AMOUNT)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (amount.compareTo(minAmount) < 0 || amount.compareTo(maxAmount) > 0) {
            throw new InvalidRequestException(
                    "Top-up amount must be between " + minAmount + " and " + maxAmount + " EGP"
            );
        }

        Account targetAccount = accountRepository.findById(customerId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found: " + customerId));
        if (!(targetAccount instanceof Customer)) {
            throw new ResourceNotFoundException("Customer not found: " + customerId);
        }

        Wallet wallet = walletRepository.findByUserIdForUpdate(customerId)
                .or(() -> walletRepository.findByUserId(customerId))
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for customer: " + customerId));

        BigDecimal previousAvailable = sumBucket(wallet.getId(), BalanceBucket.AVAILABLE);
        String reason = (request.reason() != null && !request.reason().isBlank())
                ? request.reason().trim()
                : "Agent cash deposit by agent " + agentId;

        LedgerEntry entry = LedgerEntry.builder()
                .walletId(wallet.getId())
                .performedByUserId(agentId)
                .entryType(TransactionType.TOP_UP)
                .balanceType(BalanceBucket.AVAILABLE)
                .topupMethod(TopUpMethod.AGENT_CASH)
                .amount(amount)
                .reason(reason)
                .build();
        LedgerEntry saved = ledgerEntryRepository.save(entry);

        BigDecimal newAvailable = sumBucket(wallet.getId(), BalanceBucket.AVAILABLE);
        BigDecimal held = sumBucket(wallet.getId(), BalanceBucket.HELD);

        recordWalletAudit(
                agentId,
                "WALLET_TOP_UP_AGENT_CASH",
                wallet.getId(),
                auditMap("availableBalance", previousAvailable),
                auditMap("availableBalance", newAvailable,
                        "topUpAmount", amount,
                        "topUpMethod", TopUpMethod.AGENT_CASH.name(),
                        "customerId", customerId,
                        "entryId", saved.getId()),
                reason
        );

        return new TopUpResponse(
                saved.getId(),
                wallet.getId(),
                amount,
                TopUpMethod.AGENT_CASH,
                newAvailable,
                held,
                wallet.getCurrency(),
                saved.getCreatedAt()
        );
    }

    private Wallet lockWallet(Long walletId) {
        return walletRepository.findByIdForUpdate(walletId)
                .or(() -> walletRepository.findById(walletId))
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));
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
