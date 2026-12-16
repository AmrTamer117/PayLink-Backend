package com.paylink.wallet.service;

import com.paylink.common.exception.InsufficientFundsException;
import com.paylink.common.service.AuditService;
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.LedgerEntry;
import com.paylink.wallet.model.TransactionType;
import com.paylink.wallet.model.Wallet;
import com.paylink.wallet.model.WalletType;
import com.paylink.wallet.repository.AccountRepository;
import com.paylink.wallet.repository.LedgerEntryRepository;
import com.paylink.wallet.repository.WalletRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WalletLedgerServiceTest {

    private static final Long CUSTOMER_WALLET_ID = 10L;
    private static final Long PLATFORM_WALLET_ID = 1L;
    private static final Long PAYMENT_ID = 100L;
    private static final Long USER_ID = 42L;

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private WalletRepository walletRepository;

    @Mock
    private LedgerEntryRepository ledgerEntryRepository;

    @Mock
    private AuditService auditService;

    @InjectMocks
    private WalletService walletService;

    @Test
    void holdFunds_SufficientAvailableBalance_WritesPairedAvailableDebitAndHeldCredit() {
        Wallet customerWallet = walletOf(CUSTOMER_WALLET_ID, USER_ID, WalletType.CUSTOMER);
        when(walletRepository.findById(CUSTOMER_WALLET_ID)).thenReturn(Optional.of(customerWallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(CUSTOMER_WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("500.00"));

        BigDecimal total = new BigDecimal("352.50");
        walletService.holdFunds(CUSTOMER_WALLET_ID, PAYMENT_ID, USER_ID, total, "Hold funds for ElectroCo payment");

        ArgumentCaptor<LedgerEntry> captor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository, times(2)).save(captor.capture());

        List<LedgerEntry> saved = captor.getAllValues();
        assertThat(saved).hasSize(2);

        LedgerEntry availableDebit = saved.stream()
                .filter(e -> e.getBalanceType() == BalanceBucket.AVAILABLE)
                .findFirst()
                .orElseThrow();
        LedgerEntry heldCredit = saved.stream()
                .filter(e -> e.getBalanceType() == BalanceBucket.HELD)
                .findFirst()
                .orElseThrow();

        assertThat(availableDebit.getWalletId()).isEqualTo(CUSTOMER_WALLET_ID);
        assertThat(availableDebit.getPaymentId()).isEqualTo(PAYMENT_ID);
        assertThat(availableDebit.getPerformedByUserId()).isEqualTo(USER_ID);
        assertThat(availableDebit.getEntryType()).isEqualTo(TransactionType.HOLD);
        assertThat(availableDebit.getAmount()).isEqualByComparingTo(new BigDecimal("-352.50"));

        assertThat(heldCredit.getWalletId()).isEqualTo(CUSTOMER_WALLET_ID);
        assertThat(heldCredit.getPaymentId()).isEqualTo(PAYMENT_ID);
        assertThat(heldCredit.getPerformedByUserId()).isEqualTo(USER_ID);
        assertThat(heldCredit.getEntryType()).isEqualTo(TransactionType.HOLD);
        assertThat(heldCredit.getAmount()).isEqualByComparingTo(new BigDecimal("352.50"));
    }

    @Test
    void holdFunds_InsufficientAvailableBalance_ThrowsInsufficientFundsExceptionAndWritesZeroEntries() {
        Wallet customerWallet = walletOf(CUSTOMER_WALLET_ID, USER_ID, WalletType.CUSTOMER);
        when(walletRepository.findById(CUSTOMER_WALLET_ID)).thenReturn(Optional.of(customerWallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(CUSTOMER_WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("300.00"));

        assertThatThrownBy(() -> walletService.holdFunds(
                CUSTOMER_WALLET_ID,
                PAYMENT_ID,
                USER_ID,
                new BigDecimal("352.50"),
                "Hold funds exceeding available balance"
        ))
                .isInstanceOf(InsufficientFundsException.class);

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
        verify(ledgerEntryRepository, never()).saveAll(any());
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void captureFunds_SufficientHeldBalance_WritesChargeOnWalletAndFeeIncomeOnPlatformWallet() {
        Wallet customerWallet = walletOf(CUSTOMER_WALLET_ID, USER_ID, WalletType.CUSTOMER);
        Wallet platformWallet = walletOf(PLATFORM_WALLET_ID, null, WalletType.PLATFORM);

        when(walletRepository.findById(CUSTOMER_WALLET_ID)).thenReturn(Optional.of(customerWallet));
        when(walletRepository.findByWalletType(WalletType.PLATFORM)).thenReturn(Optional.of(platformWallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(CUSTOMER_WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("352.50"));

        walletService.captureFunds(
                CUSTOMER_WALLET_ID,
                PAYMENT_ID,
                USER_ID,
                new BigDecimal("352.50"),
                new BigDecimal("2.50"),
                "Capture confirmed ElectroCo payment"
        );

        ArgumentCaptor<LedgerEntry> captor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository, times(2)).save(captor.capture());

        List<LedgerEntry> saved = captor.getAllValues();
        assertThat(saved).hasSize(2);

        LedgerEntry chargeEntry = saved.stream()
                .filter(e -> e.getEntryType() == TransactionType.CHARGE)
                .findFirst()
                .orElseThrow();
        LedgerEntry feeIncomeEntry = saved.stream()
                .filter(e -> e.getEntryType() == TransactionType.FEE_INCOME)
                .findFirst()
                .orElseThrow();

        assertThat(chargeEntry.getWalletId()).isEqualTo(CUSTOMER_WALLET_ID);
        assertThat(chargeEntry.getPaymentId()).isEqualTo(PAYMENT_ID);
        assertThat(chargeEntry.getBalanceType()).isEqualTo(BalanceBucket.HELD);
        assertThat(chargeEntry.getAmount()).isEqualByComparingTo(new BigDecimal("-352.50"));

        assertThat(feeIncomeEntry.getWalletId()).isEqualTo(PLATFORM_WALLET_ID);
        assertThat(feeIncomeEntry.getPaymentId()).isEqualTo(PAYMENT_ID);
        assertThat(feeIncomeEntry.getBalanceType()).isEqualTo(BalanceBucket.AVAILABLE);
        assertThat(feeIncomeEntry.getAmount()).isEqualByComparingTo(new BigDecimal("2.50"));
    }

    @Test
    void captureFunds_HeldBalanceLessThanAmount_RejectsAndWritesNothing() {
        Wallet customerWallet = walletOf(CUSTOMER_WALLET_ID, USER_ID, WalletType.CUSTOMER);
        when(walletRepository.findById(CUSTOMER_WALLET_ID)).thenReturn(Optional.of(customerWallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(CUSTOMER_WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("100.00"));

        assertThatThrownBy(() -> walletService.captureFunds(
                CUSTOMER_WALLET_ID,
                PAYMENT_ID,
                USER_ID,
                new BigDecimal("352.50"),
                new BigDecimal("2.50"),
                "Over-capture attempt violating OQ-19"
        ))
                .isInstanceOf(InsufficientFundsException.class);

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
        verify(ledgerEntryRepository, never()).saveAll(any());
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void releaseFunds_SufficientHeldBalance_WritesPairedHeldDebitAndAvailableCredit() {
        Wallet customerWallet = walletOf(CUSTOMER_WALLET_ID, USER_ID, WalletType.CUSTOMER);
        when(walletRepository.findById(CUSTOMER_WALLET_ID)).thenReturn(Optional.of(customerWallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(CUSTOMER_WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("352.50"));

        walletService.releaseFunds(
                CUSTOMER_WALLET_ID,
                PAYMENT_ID,
                USER_ID,
                new BigDecimal("352.50"),
                "Release hold after biller refusal"
        );

        ArgumentCaptor<LedgerEntry> captor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository, times(2)).save(captor.capture());

        List<LedgerEntry> saved = captor.getAllValues();
        assertThat(saved).hasSize(2);

        LedgerEntry heldDebit = saved.stream()
                .filter(e -> e.getBalanceType() == BalanceBucket.HELD)
                .findFirst()
                .orElseThrow();
        LedgerEntry availableCredit = saved.stream()
                .filter(e -> e.getBalanceType() == BalanceBucket.AVAILABLE)
                .findFirst()
                .orElseThrow();

        assertThat(heldDebit.getWalletId()).isEqualTo(CUSTOMER_WALLET_ID);
        assertThat(heldDebit.getPaymentId()).isEqualTo(PAYMENT_ID);
        assertThat(heldDebit.getEntryType()).isEqualTo(TransactionType.RELEASE);
        assertThat(heldDebit.getAmount()).isEqualByComparingTo(new BigDecimal("-352.50"));

        assertThat(availableCredit.getWalletId()).isEqualTo(CUSTOMER_WALLET_ID);
        assertThat(availableCredit.getPaymentId()).isEqualTo(PAYMENT_ID);
        assertThat(availableCredit.getEntryType()).isEqualTo(TransactionType.RELEASE);
        assertThat(availableCredit.getAmount()).isEqualByComparingTo(new BigDecimal("352.50"));
    }

    @Test
    void holdAndCapture_ExactBigDecimalPrecision_MaintainsScale2WithNoRoundingDrift() {
        Wallet customerWallet = walletOf(CUSTOMER_WALLET_ID, USER_ID, WalletType.CUSTOMER);
        Wallet platformWallet = walletOf(PLATFORM_WALLET_ID, null, WalletType.PLATFORM);

        when(walletRepository.findById(CUSTOMER_WALLET_ID)).thenReturn(Optional.of(customerWallet));
        when(walletRepository.findByWalletType(WalletType.PLATFORM)).thenReturn(Optional.of(platformWallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(CUSTOMER_WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("500.00"));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(CUSTOMER_WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("352.50"));

        BigDecimal total = new BigDecimal("352.50");
        BigDecimal fee = new BigDecimal("2.50");

        walletService.holdFunds(CUSTOMER_WALLET_ID, PAYMENT_ID, USER_ID, total, "Exact precision hold");
        walletService.captureFunds(CUSTOMER_WALLET_ID, PAYMENT_ID, USER_ID, total, fee, "Exact precision capture");

        ArgumentCaptor<LedgerEntry> captor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository, times(4)).save(captor.capture());

        List<LedgerEntry> allEntries = captor.getAllValues();
        assertThat(allEntries).allSatisfy(entry -> assertThat(entry.getAmount().scale()).isEqualTo(2));

        BigDecimal holdNetSum = allEntries.stream()
                .filter(e -> e.getEntryType() == TransactionType.HOLD)
                .map(LedgerEntry::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(holdNetSum).isEqualTo(new BigDecimal("0.00"));

        LedgerEntry feeEntry = allEntries.stream()
                .filter(e -> e.getEntryType() == TransactionType.FEE_INCOME)
                .findFirst()
                .orElseThrow();
        assertThat(feeEntry.getAmount()).isEqualTo(new BigDecimal("2.50"));
    }

    @Test
    void holdCaptureAndRelease_RecordAuditLogOnEveryMoneyMovement() {
        Wallet customerWallet = walletOf(CUSTOMER_WALLET_ID, USER_ID, WalletType.CUSTOMER);
        Wallet platformWallet = walletOf(PLATFORM_WALLET_ID, null, WalletType.PLATFORM);

        when(walletRepository.findById(CUSTOMER_WALLET_ID)).thenReturn(Optional.of(customerWallet));
        when(walletRepository.findByWalletType(WalletType.PLATFORM)).thenReturn(Optional.of(platformWallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(CUSTOMER_WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("1000.00"));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(CUSTOMER_WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("352.50"));

        walletService.holdFunds(CUSTOMER_WALLET_ID, PAYMENT_ID, USER_ID, new BigDecimal("352.50"), "Hold audit check");
        walletService.captureFunds(
                CUSTOMER_WALLET_ID, PAYMENT_ID, USER_ID,
                new BigDecimal("352.50"), new BigDecimal("2.50"), "Capture audit check"
        );
        walletService.releaseFunds(
                CUSTOMER_WALLET_ID, PAYMENT_ID, USER_ID, new BigDecimal("352.50"), "Release audit check"
        );

        verify(auditService, times(3)).record(
                eq(USER_ID),
                anyString(),
                eq("WALLET"),
                eq(CUSTOMER_WALLET_ID),
                any(),
                any(),
                anyString()
        );
    }

    private Wallet walletOf(Long id, Long userId, WalletType walletType) {
        return Wallet.builder()
                .id(id)
                .userId(userId)
                .walletType(walletType)
                .currency("EGP")
                .version(0L)
                .build();
    }
}
