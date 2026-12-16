package com.paylink.wallet.service;

import com.paylink.common.exception.InsufficientFundsException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.AuditService;
import com.paylink.wallet.dto.CustomerProfileDto;
import com.paylink.wallet.dto.WalletBalanceDto;
import com.paylink.wallet.model.Account;
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.model.LedgerEntry;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.TransactionType;
import com.paylink.wallet.model.VerificationLevel;
import com.paylink.wallet.model.Wallet;
import com.paylink.wallet.model.WalletType;
import com.paylink.wallet.repository.AccountRepository;
import com.paylink.wallet.repository.LedgerEntryRepository;
import com.paylink.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class WalletService {

    private static final int MONEY_SCALE = 2;
    private static final String AUDIT_ENTITY_WALLET = "WALLET";

    private final AccountRepository accountRepository;
    private final WalletRepository walletRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final AuditService auditService;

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

    @Transactional
    public void holdFunds(Long walletId, Long paymentId, Long performedByUserId,
                          BigDecimal totalAmount, String reason) {
        BigDecimal amount = requirePositiveAmount(totalAmount, "Hold amount");
        Wallet wallet = lockWallet(walletId);
        BigDecimal available = sumBucket(wallet.getId(), BalanceBucket.AVAILABLE);

        if (available.compareTo(amount) < 0) {
            throw new InsufficientFundsException(
                    "Insufficient available balance on wallet " + wallet.getId()
            );
        }

        ledgerEntryRepository.save(LedgerEntry.builder()
                .walletId(wallet.getId())
                .paymentId(paymentId)
                .performedByUserId(performedByUserId)
                .entryType(TransactionType.HOLD)
                .balanceType(BalanceBucket.AVAILABLE)
                .amount(amount.negate())
                .reason(reason)
                .build());

        ledgerEntryRepository.save(LedgerEntry.builder()
                .walletId(wallet.getId())
                .paymentId(paymentId)
                .performedByUserId(performedByUserId)
                .entryType(TransactionType.HOLD)
                .balanceType(BalanceBucket.HELD)
                .amount(amount)
                .reason(reason)
                .build());

        Map<String, Object> oldValue = new LinkedHashMap<>();
        oldValue.put("availableBalance", available);

        Map<String, Object> newValue = new LinkedHashMap<>();
        newValue.put("availableBalance", available.subtract(amount));
        newValue.put("heldAmount", amount);
        newValue.put("paymentId", paymentId);

        auditService.record(
                performedByUserId,
                "WALLET_HOLD",
                AUDIT_ENTITY_WALLET,
                wallet.getId(),
                oldValue,
                newValue,
                reason
        );
    }

    @Transactional
    public void captureHold(Long walletId, Long paymentId, Long performedByUserId,
                            BigDecimal totalAmount, BigDecimal serviceFee, String reason) {
        BigDecimal amount = requirePositiveAmount(totalAmount, "Capture amount");
        BigDecimal fee = requireNonNegativeAmount(serviceFee, "Service fee");
        if (fee.compareTo(amount) > 0) {
            throw new InvalidRequestException("Service fee cannot exceed total capture amount");
        }

        Wallet wallet = lockWallet(walletId);
        BigDecimal held = sumBucket(wallet.getId(), BalanceBucket.HELD);

        if (held.compareTo(amount) < 0) {
            throw new InsufficientFundsException(
                    "Insufficient held balance on wallet " + wallet.getId()
            );
        }

        Wallet platformWallet = walletRepository.findByWalletType(WalletType.PLATFORM)
                .orElseThrow(() -> new ResourceNotFoundException("Platform wallet not found"));

        ledgerEntryRepository.save(LedgerEntry.builder()
                .walletId(wallet.getId())
                .paymentId(paymentId)
                .performedByUserId(performedByUserId)
                .entryType(TransactionType.CHARGE)
                .balanceType(BalanceBucket.HELD)
                .amount(amount.negate())
                .reason(reason)
                .build());

        ledgerEntryRepository.save(LedgerEntry.builder()
                .walletId(platformWallet.getId())
                .paymentId(paymentId)
                .performedByUserId(performedByUserId)
                .entryType(TransactionType.FEE_INCOME)
                .balanceType(BalanceBucket.AVAILABLE)
                .amount(fee)
                .reason(reason)
                .build());

        Map<String, Object> oldValue = new LinkedHashMap<>();
        oldValue.put("heldBalance", held);

        Map<String, Object> newValue = new LinkedHashMap<>();
        newValue.put("heldBalance", held.subtract(amount));
        newValue.put("capturedAmount", amount);
        newValue.put("feeIncome", fee);
        newValue.put("paymentId", paymentId);

        auditService.record(
                performedByUserId,
                "WALLET_CAPTURE",
                AUDIT_ENTITY_WALLET,
                wallet.getId(),
                oldValue,
                newValue,
                reason
        );
    }

    @Transactional
    public void captureFunds(Long walletId, Long paymentId, Long performedByUserId,
                             BigDecimal totalAmount, BigDecimal serviceFee, String reason) {
        captureHold(walletId, paymentId, performedByUserId, totalAmount, serviceFee, reason);
    }

    @Transactional
    public void releaseHold(Long walletId, Long paymentId, Long performedByUserId,
                            BigDecimal totalAmount, String reason) {
        BigDecimal amount = requirePositiveAmount(totalAmount, "Release amount");
        Wallet wallet = lockWallet(walletId);
        BigDecimal held = sumBucket(wallet.getId(), BalanceBucket.HELD);

        if (held.compareTo(amount) < 0) {
            throw new InsufficientFundsException(
                    "Insufficient held balance on wallet " + wallet.getId()
            );
        }

        ledgerEntryRepository.save(LedgerEntry.builder()
                .walletId(wallet.getId())
                .paymentId(paymentId)
                .performedByUserId(performedByUserId)
                .entryType(TransactionType.RELEASE)
                .balanceType(BalanceBucket.HELD)
                .amount(amount.negate())
                .reason(reason)
                .build());

        ledgerEntryRepository.save(LedgerEntry.builder()
                .walletId(wallet.getId())
                .paymentId(paymentId)
                .performedByUserId(performedByUserId)
                .entryType(TransactionType.RELEASE)
                .balanceType(BalanceBucket.AVAILABLE)
                .amount(amount)
                .reason(reason)
                .build());

        Map<String, Object> oldValue = new LinkedHashMap<>();
        oldValue.put("heldBalance", held);

        Map<String, Object> newValue = new LinkedHashMap<>();
        newValue.put("heldBalance", held.subtract(amount));
        newValue.put("releasedAmount", amount);
        newValue.put("paymentId", paymentId);

        auditService.record(
                performedByUserId,
                "WALLET_RELEASE",
                AUDIT_ENTITY_WALLET,
                wallet.getId(),
                oldValue,
                newValue,
                reason
        );
    }

    @Transactional
    public void releaseFunds(Long walletId, Long paymentId, Long performedByUserId,
                             BigDecimal totalAmount, String reason) {
        releaseHold(walletId, paymentId, performedByUserId, totalAmount, reason);
    }

    @Transactional(readOnly = true)
    public List<LedgerEntry> getLedgerEntriesByPaymentId(Long paymentId) {
        return ledgerEntryRepository.findByPaymentIdOrderByCreatedAtAsc(paymentId);
    }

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

    private Wallet lockWallet(Long walletId) {
        return walletRepository.findByIdForUpdate(walletId)
                .or(() -> walletRepository.findById(walletId))
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));
    }

    private BigDecimal sumBucket(Long walletId, BalanceBucket bucket) {
        BigDecimal sum = ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(walletId, bucket);
        if (sum == null) {
            return BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        }
        return sum.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private BigDecimal requirePositiveAmount(BigDecimal value, String label) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException(label + " must be greater than zero");
        }
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private BigDecimal requireNonNegativeAmount(BigDecimal value, String label) {
        if (value == null || value.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidRequestException(label + " must not be negative");
        }
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }
}
