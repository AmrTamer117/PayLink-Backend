package com.paylink.wallet.service;

import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.AuditService;
import com.paylink.common.service.ConfigurationService;
import com.paylink.wallet.dto.AccountBlockStatusResponse;
import com.paylink.wallet.dto.AccountProfileResponse;
import com.paylink.wallet.dto.AgentCashTopUpRequest;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.PagedTransactionHistoryResponse;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.dto.WalletBalanceDto;
import com.paylink.wallet.exception.CardAuthorizationException;
import com.paylink.wallet.model.AccountStatus;
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.model.LedgerEntry;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.SupportAccount;
import com.paylink.wallet.model.TopUpMethod;
import com.paylink.wallet.model.TransactionType;
import com.paylink.wallet.model.VerificationLevel;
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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WalletEndpointsServiceTest {

    private static final Long CUSTOMER_ID = 42L;
    private static final Long OTHER_CUSTOMER_ID = 84L;
    private static final Long SUPPORT_ID = 99L;
    private static final Long AGENT_ID = 77L;
    private static final Long WALLET_ID = 10L;

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private WalletRepository walletRepository;

    @Mock
    private LedgerEntryRepository ledgerEntryRepository;

    @Mock
    private AuditService auditService;

    @Mock
    private ConfigurationService configurationService;

    @InjectMocks
    private WalletService walletService;

    // =========================================================================
    // Account Profile (FR-1 / US-01 Scenario 2)
    // =========================================================================

    @Test
    void getAccountProfile_BasicCustomer_ReturnsProfileWithConfiguredBasicDailyLimit() {
        Customer customer = buildCustomer(CUSTOMER_ID, VerificationLevel.BASIC);
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);

        when(accountRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
        when(walletRepository.findByUserId(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_BASIC))
                .thenReturn(new BigDecimal("5000.00"));

        AccountProfileResponse response = walletService.getAccountProfile(CUSTOMER_ID);

        assertThat(response.userId()).isEqualTo(CUSTOMER_ID);
        assertThat(response.fullName()).isEqualTo("Omar Khaled");
        assertThat(response.phoneNumber()).isEqualTo("01012345678");
        assertThat(response.email()).isEqualTo("omar@example.com");
        assertThat(response.role()).isEqualTo(Role.CUSTOMER);
        assertThat(response.preferredLanguage()).isEqualTo(PreferredLanguage.EN);
        assertThat(response.status()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(response.verificationLevel()).isEqualTo(VerificationLevel.BASIC);
        assertThat(response.dailyLimit()).isEqualByComparingTo(new BigDecimal("5000.00"));
        assertThat(response.walletId()).isEqualTo(WALLET_ID);
    }

    @Test
    void getAccountProfile_VerifiedCustomer_ReturnsConfiguredVerifiedDailyLimit() {
        Customer customer = buildCustomer(CUSTOMER_ID, VerificationLevel.VERIFIED);
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);

        when(accountRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
        when(walletRepository.findByUserId(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_VERIFIED))
                .thenReturn(new BigDecimal("30000.00"));

        AccountProfileResponse response = walletService.getAccountProfile(CUSTOMER_ID);

        assertThat(response.verificationLevel()).isEqualTo(VerificationLevel.VERIFIED);
        assertThat(response.dailyLimit()).isEqualByComparingTo(new BigDecimal("30000.00"));
    }

    @Test
    void getAccountProfile_SupportUser_ReturnsProfileWithoutCustomerLimitOrWallet() {
        SupportAccount support = SupportAccount.builder()
                .id(SUPPORT_ID)
                .role(Role.SUPPORT)
                .fullName("Support Specialist")
                .phoneNumber("01112345678")
                .email("support@paylink.eg")
                .passwordHash("hashed")
                .preferredLanguage(PreferredLanguage.AR)
                .status(AccountStatus.ACTIVE)
                .createdAt(Instant.parse("2026-12-01T10:00:00Z"))
                .build();

        when(accountRepository.findById(SUPPORT_ID)).thenReturn(Optional.of(support));
        when(walletRepository.findByUserId(SUPPORT_ID)).thenReturn(Optional.empty());

        AccountProfileResponse response = walletService.getAccountProfile(SUPPORT_ID);

        assertThat(response.userId()).isEqualTo(SUPPORT_ID);
        assertThat(response.role()).isEqualTo(Role.SUPPORT);
        assertThat(response.verificationLevel()).isNull();
        assertThat(response.dailyLimit()).isNull();
        assertThat(response.walletId()).isNull();
    }

    @Test
    void getAccountProfile_UnknownAccount_ThrowsResourceNotFoundException() {
        when(accountRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> walletService.getAccountProfile(999L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // =========================================================================
    // Wallet Balance & Cross-Customer Access Control (FR-4 / US-03 Scenario 4)
    // =========================================================================

    @Test
    void getBalanceByUserId_ExistingWallet_ReturnsScale2AvailableAndHeldBalances() {
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        when(walletRepository.findByUserId(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("1250.5"));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("350"));

        WalletBalanceDto balance = walletService.getBalanceByUserId(CUSTOMER_ID);

        assertThat(balance.walletId()).isEqualTo(WALLET_ID);
        assertThat(balance.userId()).isEqualTo(CUSTOMER_ID);
        assertThat(balance.currency()).isEqualTo("EGP");
        assertThat(balance.availableBalance()).isEqualTo(new BigDecimal("1250.50"));
        assertThat(balance.heldBalance()).isEqualTo(new BigDecimal("350.00"));
    }

    @Test
    void getBalanceByUserId_EmptyLedger_ReturnsZeroPointZeroZeroBalances() {
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        when(walletRepository.findByUserId(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(null);
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.HELD))
                .thenReturn(BigDecimal.ZERO);

        WalletBalanceDto balance = walletService.getBalanceByUserId(CUSTOMER_ID);

        assertThat(balance.availableBalance()).isEqualTo(new BigDecimal("0.00"));
        assertThat(balance.heldBalance()).isEqualTo(new BigDecimal("0.00"));
    }

    @Test
    void getBalanceForActor_CustomerOwner_ReturnsBalance() {
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        when(walletRepository.findByUserId(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("500.00"));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("0.00"));

        WalletBalanceDto balance = walletService.getBalanceForActor(CUSTOMER_ID, CUSTOMER_ID, Role.CUSTOMER);

        assertThat(balance.availableBalance()).isEqualTo(new BigDecimal("500.00"));
        assertThat(balance.heldBalance()).isEqualTo(new BigDecimal("0.00"));
    }

    @Test
    void getBalanceForActor_SupportRole_ReturnsTargetCustomerBalance() {
        Wallet wallet = buildWallet(WALLET_ID, OTHER_CUSTOMER_ID);
        when(walletRepository.findByUserId(OTHER_CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("920.25"));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("100.00"));

        WalletBalanceDto balance = walletService.getBalanceForActor(OTHER_CUSTOMER_ID, SUPPORT_ID, Role.SUPPORT);

        assertThat(balance.userId()).isEqualTo(OTHER_CUSTOMER_ID);
        assertThat(balance.availableBalance()).isEqualTo(new BigDecimal("920.25"));
    }

    @Test
    void getBalanceForActor_DifferentCustomer_ThrowsAccessDeniedException() {
        assertThatThrownBy(() -> walletService.getBalanceForActor(OTHER_CUSTOMER_ID, CUSTOMER_ID, Role.CUSTOMER))
                .isInstanceOf(AccessDeniedException.class);

        verify(walletRepository, never()).findByUserId(any());
    }

    @Test
    void getBalanceForActor_AgentRole_ThrowsAccessDeniedException() {
        assertThatThrownBy(() -> walletService.getBalanceForActor(CUSTOMER_ID, AGENT_ID, Role.AGENT))
                .isInstanceOf(AccessDeniedException.class);

        verify(walletRepository, never()).findByUserId(any());
    }

    // =========================================================================
    // Paginated Transaction History (FR-4 / OQ-09 & OQ-10)
    // =========================================================================

    @Test
    void getTransactionHistory_NoFilters_QueriesUnfilteredHistoryWithPagination() {
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        Instant t2 = Instant.parse("2026-12-10T12:00:00Z");
        Instant t1 = Instant.parse("2026-12-09T12:00:00Z");
        LedgerEntry newer = buildEntry(2L, TransactionType.HOLD, new BigDecimal("-50.00"), t2);
        LedgerEntry older = buildEntry(1L, TransactionType.TOP_UP, new BigDecimal("200.00"), t1);
        Page<LedgerEntry> pageResult = new PageImpl<>(List.of(newer, older), PageRequest.of(0, 20), 2);

        when(walletRepository.findByUserId(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.findHistory(eq(WALLET_ID), any(Pageable.class))).thenReturn(pageResult);

        PagedTransactionHistoryResponse history = walletService.getTransactionHistory(
                CUSTOMER_ID, null, null, null, 0, 20
        );

        assertThat(history.content()).hasSize(2);
        assertThat(history.content().get(0).entryId()).isEqualTo(2L);
        assertThat(history.content().get(1).entryId()).isEqualTo(1L);
        assertThat(history.page()).isZero();
        assertThat(history.size()).isEqualTo(20);
        assertThat(history.totalElements()).isEqualTo(2L);
        assertThat(history.totalPages()).isEqualTo(1);
        assertThat(history.hasNext()).isFalse();
        assertThat(history.hasPrevious()).isFalse();
    }

    @Test
    void getTransactionHistory_FilterByEntryTypeOnly_CallsEntryTypeQuery() {
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        LedgerEntry topUp = buildEntry(5L, TransactionType.TOP_UP, new BigDecimal("100.00"),
                Instant.parse("2026-12-11T09:00:00Z"));
        Page<LedgerEntry> pageResult = new PageImpl<>(List.of(topUp), PageRequest.of(0, 10), 1);

        when(walletRepository.findByUserId(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.findHistoryByEntryType(
                eq(WALLET_ID), eq(TransactionType.TOP_UP), any(Pageable.class)
        )).thenReturn(pageResult);

        PagedTransactionHistoryResponse history = walletService.getTransactionHistory(
                CUSTOMER_ID, TransactionType.TOP_UP, null, null, 0, 10
        );

        assertThat(history.content()).hasSize(1);
        assertThat(history.content().get(0).entryType()).isEqualTo(TransactionType.TOP_UP);
    }

    @Test
    void getTransactionHistory_FilterByEntryTypeAndDateRange_CallsCombinedQuery() {
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        Instant from = Instant.parse("2026-12-01T00:00:00Z");
        Instant to = Instant.parse("2026-12-31T23:59:59Z");
        Page<LedgerEntry> emptyPage = new PageImpl<>(List.of(), PageRequest.of(0, 20), 0);

        when(walletRepository.findByUserId(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.findHistoryByEntryTypeAndDateRange(
                eq(WALLET_ID), eq(TransactionType.CHARGE), eq(from), eq(to), any(Pageable.class)
        )).thenReturn(emptyPage);

        PagedTransactionHistoryResponse history = walletService.getTransactionHistory(
                CUSTOMER_ID, TransactionType.CHARGE, from, to, 0, 20
        );

        assertThat(history.content()).isEmpty();
        assertThat(history.totalElements()).isZero();
    }

    @Test
    void getTransactionHistory_SizeExceedsMax100_ThrowsInvalidRequestException() {
        assertThatThrownBy(() -> walletService.getTransactionHistory(
                CUSTOMER_ID, null, null, null, 0, 101
        )).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void getTransactionHistory_ExactMaxSize100AndSingleSidedDateFilter_Succeeds() {
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        Instant from = Instant.parse("2026-12-01T00:00:00Z");
        Page<LedgerEntry> emptyPage = new PageImpl<>(List.of(), PageRequest.of(0, 100), 0);

        when(walletRepository.findByUserId(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.findHistoryByDateRange(
                eq(WALLET_ID), eq(from), any(Instant.class), eq(PageRequest.of(0, 100))
        )).thenReturn(emptyPage);

        PagedTransactionHistoryResponse history = walletService.getTransactionHistory(
                CUSTOMER_ID, null, from, null, 0, 100
        );

        assertThat(history.size()).isEqualTo(100);
        assertThat(history.content()).isEmpty();
    }

    @Test
    void getTransactionHistory_NegativePageOrZeroSizeOrInvertedDates_ThrowsInvalidRequestException() {
        assertThatThrownBy(() -> walletService.getTransactionHistory(
                CUSTOMER_ID, null, null, null, -1, 20
        )).isInstanceOf(InvalidRequestException.class);

        assertThatThrownBy(() -> walletService.getTransactionHistory(
                CUSTOMER_ID, null, null, null, 0, 0
        )).isInstanceOf(InvalidRequestException.class);

        Instant later = Instant.parse("2026-12-20T00:00:00Z");
        Instant earlier = Instant.parse("2026-12-10T00:00:00Z");
        assertThatThrownBy(() -> walletService.getTransactionHistory(
                CUSTOMER_ID, null, later, earlier, 0, 20
        )).isInstanceOf(InvalidRequestException.class);
    }

    // =========================================================================
    // Card Top-Up (FR-3)
    // =========================================================================

    @Test
    void topUpByCard_ValidRequest_PostsTopUpEntryAndAuditLog() {
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        stubTopUpBounds();
        when(walletRepository.findByUserIdForUpdate(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("100.00"), new BigDecimal("350.00"));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("0.00"));
        when(ledgerEntryRepository.save(any(LedgerEntry.class))).thenAnswer(invocation -> {
            LedgerEntry input = invocation.getArgument(0);
            return LedgerEntry.builder()
                    .id(501L)
                    .walletId(input.getWalletId())
                    .performedByUserId(input.getPerformedByUserId())
                    .entryType(input.getEntryType())
                    .balanceType(input.getBalanceType())
                    .topupMethod(input.getTopupMethod())
                    .amount(input.getAmount())
                    .reason(input.getReason())
                    .createdAt(Instant.parse("2026-12-16T15:00:00Z"))
                    .build();
        });

        CardTopUpRequest request = new CardTopUpRequest(new BigDecimal("250.00"), "4111111111114242", false);
        TopUpResponse response = walletService.topUpByCard(CUSTOMER_ID, request);

        assertThat(response.entryId()).isEqualTo(501L);
        assertThat(response.walletId()).isEqualTo(WALLET_ID);
        assertThat(response.amount()).isEqualTo(new BigDecimal("250.00"));
        assertThat(response.topupMethod()).isEqualTo(TopUpMethod.CARD);
        assertThat(response.availableBalance()).isEqualTo(new BigDecimal("350.00"));
        assertThat(response.heldBalance()).isEqualTo(new BigDecimal("0.00"));
        assertThat(response.currency()).isEqualTo("EGP");

        ArgumentCaptor<LedgerEntry> entryCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository).save(entryCaptor.capture());
        LedgerEntry saved = entryCaptor.getValue();
        assertThat(saved.getWalletId()).isEqualTo(WALLET_ID);
        assertThat(saved.getPerformedByUserId()).isEqualTo(CUSTOMER_ID);
        assertThat(saved.getEntryType()).isEqualTo(TransactionType.TOP_UP);
        assertThat(saved.getBalanceType()).isEqualTo(BalanceBucket.AVAILABLE);
        assertThat(saved.getTopupMethod()).isEqualTo(TopUpMethod.CARD);
        assertThat(saved.getAmount()).isEqualTo(new BigDecimal("250.00"));
        assertThat(saved.getReason()).contains("4242").doesNotContain("4111111111114242");

        verify(auditService).record(
                eq(CUSTOMER_ID),
                eq("WALLET_TOP_UP_CARD"),
                eq("WALLET"),
                eq(WALLET_ID),
                any(),
                any(),
                anyString()
        );
    }

    @Test
    void topUpByCard_ZeroNegativeOrOutOfBoundsAmount_RejectsWithoutWrites() {
        stubTopUpBounds();

        List<BigDecimal> invalidAmounts = List.of(
                BigDecimal.ZERO,
                new BigDecimal("-50.00"),
                new BigDecimal("9.99"),
                new BigDecimal("10000.01")
        );

        for (BigDecimal amount : invalidAmounts) {
            CardTopUpRequest request = new CardTopUpRequest(amount, "4111111111114242", false);
            assertThatThrownBy(() -> walletService.topUpByCard(CUSTOMER_ID, request))
                    .isInstanceOf(InvalidRequestException.class);
        }

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void topUpByCard_CardEndingIn0000_ThrowsCardAuthorizationExceptionAndWritesNothing() {
        stubTopUpBounds();
        CardTopUpRequest request = new CardTopUpRequest(new BigDecimal("100.00"), "4111111111110000", false);

        assertThatThrownBy(() -> walletService.topUpByCard(CUSTOMER_ID, request))
                .isInstanceOf(CardAuthorizationException.class);

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void topUpByCard_ExplicitSimulateFailureFlag_ThrowsCardAuthorizationExceptionAndWritesNothing() {
        stubTopUpBounds();
        CardTopUpRequest request = new CardTopUpRequest(new BigDecimal("100.00"), "4111111111114242", true);

        assertThatThrownBy(() -> walletService.topUpByCard(CUSTOMER_ID, request))
                .isInstanceOf(CardAuthorizationException.class);

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void topUpByCard_ExactMinAndMaxInclusiveBounds_Succeed() {
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        stubTopUpBounds();
        when(walletRepository.findByUserIdForUpdate(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("0.00"), new BigDecimal("10.00"),
                        new BigDecimal("10.00"), new BigDecimal("10010.00"));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("0.00"));
        when(ledgerEntryRepository.save(any(LedgerEntry.class))).thenAnswer(invocation -> {
            LedgerEntry input = invocation.getArgument(0);
            return LedgerEntry.builder()
                    .id(700L)
                    .walletId(input.getWalletId())
                    .performedByUserId(input.getPerformedByUserId())
                    .entryType(input.getEntryType())
                    .balanceType(input.getBalanceType())
                    .topupMethod(input.getTopupMethod())
                    .amount(input.getAmount())
                    .reason(input.getReason())
                    .createdAt(Instant.parse("2026-12-16T17:00:00Z"))
                    .build();
        });

        TopUpResponse minResp = walletService.topUpByCard(
                CUSTOMER_ID, new CardTopUpRequest(new BigDecimal("10.00"), "4111111111114242", false)
        );
        TopUpResponse maxResp = walletService.topUpByCard(
                CUSTOMER_ID, new CardTopUpRequest(new BigDecimal("10000.00"), "4111111111114242", false)
        );

        assertThat(minResp.amount()).isEqualTo(new BigDecimal("10.00"));
        assertThat(maxResp.amount()).isEqualTo(new BigDecimal("10000.00"));
    }

    @Test
    void topUpByCard_MoreThanTwoDecimalPlaces_ThrowsInvalidRequestException() {
        CardTopUpRequest request = new CardTopUpRequest(new BigDecimal("100.125"), "4111111111114242", false);

        assertThatThrownBy(() -> walletService.topUpByCard(CUSTOMER_ID, request))
                .isInstanceOf(InvalidRequestException.class);

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
    }

    // =========================================================================
    // Agent Cash Deposit (FR-3)
    // =========================================================================

    @Test
    void topUpByAgentCash_ValidRequest_CreditsCustomerWalletWithAgentPerformedByAndAuditLog() {
        Customer customer = buildCustomer(CUSTOMER_ID, VerificationLevel.BASIC);
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        stubTopUpBounds();
        when(accountRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
        when(walletRepository.findByUserIdForUpdate(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("50.00"), new BigDecimal("550.00"));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("0.00"));
        when(ledgerEntryRepository.save(any(LedgerEntry.class))).thenAnswer(invocation -> {
            LedgerEntry input = invocation.getArgument(0);
            return LedgerEntry.builder()
                    .id(601L)
                    .walletId(input.getWalletId())
                    .performedByUserId(input.getPerformedByUserId())
                    .entryType(input.getEntryType())
                    .balanceType(input.getBalanceType())
                    .topupMethod(input.getTopupMethod())
                    .amount(input.getAmount())
                    .reason(input.getReason())
                    .createdAt(Instant.parse("2026-12-16T15:30:00Z"))
                    .build();
        });

        AgentCashTopUpRequest request = new AgentCashTopUpRequest(new BigDecimal("500.00"), "Cash deposit at Maadi kiosk");
        TopUpResponse response = walletService.topUpByAgentCash(AGENT_ID, CUSTOMER_ID, request);

        assertThat(response.entryId()).isEqualTo(601L);
        assertThat(response.topupMethod()).isEqualTo(TopUpMethod.AGENT_CASH);
        assertThat(response.amount()).isEqualTo(new BigDecimal("500.00"));
        assertThat(response.availableBalance()).isEqualTo(new BigDecimal("550.00"));

        ArgumentCaptor<LedgerEntry> entryCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository).save(entryCaptor.capture());
        LedgerEntry saved = entryCaptor.getValue();
        assertThat(saved.getWalletId()).isEqualTo(WALLET_ID);
        assertThat(saved.getPerformedByUserId()).isEqualTo(AGENT_ID);
        assertThat(saved.getEntryType()).isEqualTo(TransactionType.TOP_UP);
        assertThat(saved.getBalanceType()).isEqualTo(BalanceBucket.AVAILABLE);
        assertThat(saved.getTopupMethod()).isEqualTo(TopUpMethod.AGENT_CASH);
        assertThat(saved.getAmount()).isEqualTo(new BigDecimal("500.00"));

        verify(auditService).record(
                eq(AGENT_ID),
                eq("WALLET_TOP_UP_AGENT_CASH"),
                eq("WALLET"),
                eq(WALLET_ID),
                any(),
                any(),
                anyString()
        );
    }

    @Test
    void topUpByAgentCash_OutOfBoundsAmount_ThrowsInvalidRequestException() {
        stubTopUpBounds();

        assertThatThrownBy(() -> walletService.topUpByAgentCash(
                AGENT_ID, CUSTOMER_ID, new AgentCashTopUpRequest(new BigDecimal("5.00"), "Too small")
        )).isInstanceOf(InvalidRequestException.class);

        assertThatThrownBy(() -> walletService.topUpByAgentCash(
                AGENT_ID, CUSTOMER_ID, new AgentCashTopUpRequest(new BigDecimal("15000.00"), "Too large")
        )).isInstanceOf(InvalidRequestException.class);

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void topUpByAgentCash_TargetCustomerNotFound_ThrowsResourceNotFoundException() {
        stubTopUpBounds();
        when(accountRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> walletService.topUpByAgentCash(
                AGENT_ID, 999L, new AgentCashTopUpRequest(new BigDecimal("100.00"), "Cash deposit")
        )).isInstanceOf(ResourceNotFoundException.class);

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
    }

    @Test
    void topUpByAgentCash_TargetIsNotCustomerAccount_ThrowsResourceNotFoundException() {
        stubTopUpBounds();
        SupportAccount support = SupportAccount.builder()
                .id(SUPPORT_ID)
                .role(Role.SUPPORT)
                .fullName("Support Specialist")
                .phoneNumber("01112345678")
                .email("support@paylink.eg")
                .passwordHash("hashed")
                .build();
        when(accountRepository.findById(SUPPORT_ID)).thenReturn(Optional.of(support));

        assertThatThrownBy(() -> walletService.topUpByAgentCash(
                AGENT_ID, SUPPORT_ID, new AgentCashTopUpRequest(new BigDecimal("100.00"), "Invalid target")
        )).isInstanceOf(ResourceNotFoundException.class);

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
    }

    @Test
    void topUpByAgentCash_BlankReason_UsesDefaultAgentDepositReason() {
        Customer customer = buildCustomer(CUSTOMER_ID, VerificationLevel.BASIC);
        Wallet wallet = buildWallet(WALLET_ID, CUSTOMER_ID);
        stubTopUpBounds();
        when(accountRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
        when(walletRepository.findByUserIdForUpdate(CUSTOMER_ID)).thenReturn(Optional.of(wallet));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.AVAILABLE))
                .thenReturn(new BigDecimal("0.00"), new BigDecimal("100.00"));
        when(ledgerEntryRepository.sumAmountByWalletIdAndBalanceType(WALLET_ID, BalanceBucket.HELD))
                .thenReturn(new BigDecimal("0.00"));
        when(ledgerEntryRepository.save(any(LedgerEntry.class))).thenAnswer(invocation -> {
            LedgerEntry input = invocation.getArgument(0);
            return LedgerEntry.builder()
                    .id(602L)
                    .walletId(input.getWalletId())
                    .performedByUserId(input.getPerformedByUserId())
                    .entryType(input.getEntryType())
                    .balanceType(input.getBalanceType())
                    .topupMethod(input.getTopupMethod())
                    .amount(input.getAmount())
                    .reason(input.getReason())
                    .createdAt(Instant.parse("2026-12-16T17:15:00Z"))
                    .build();
        });

        walletService.topUpByAgentCash(AGENT_ID, CUSTOMER_ID, new AgentCashTopUpRequest(new BigDecimal("100.00"), "  "));

        ArgumentCaptor<LedgerEntry> entryCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository).save(entryCaptor.capture());
        assertThat(entryCaptor.getValue().getReason()).contains("Agent cash deposit");
    }

    @Test
    void topUpByCard_BlockedCustomer_ThrowsAccessDeniedAndWritesNothing() {
        Customer blocked = buildCustomer(CUSTOMER_ID, VerificationLevel.BASIC);
        blocked.setStatus(AccountStatus.BLOCKED);
        blocked.setManuallyBlocked(true);
        when(accountRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(blocked));

        CardTopUpRequest request = new CardTopUpRequest(new BigDecimal("100.00"), "4111111111114242", false);
        assertThatThrownBy(() -> walletService.topUpByCard(CUSTOMER_ID, request))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("blocked");

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
    }

    @Test
    void topUpByAgentCash_BlockedCustomer_ThrowsAccessDeniedAndWritesNothing() {
        Customer blocked = buildCustomer(CUSTOMER_ID, VerificationLevel.BASIC);
        blocked.setStatus(AccountStatus.BLOCKED);
        blocked.setManuallyBlocked(true);
        stubTopUpBounds();
        when(accountRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(blocked));

        assertThatThrownBy(() -> walletService.topUpByAgentCash(
                AGENT_ID, CUSTOMER_ID, new AgentCashTopUpRequest(new BigDecimal("100.00"), "Cash deposit")
        ))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("blocked");

        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
    }

    @Test
    void blockCustomerAccount_ActiveCustomer_BlocksWithAuditLogWithoutTouchingWallet() {
        Customer customer = buildCustomer(CUSTOMER_ID, VerificationLevel.BASIC);
        when(accountRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
        when(accountRepository.save(any(Customer.class))).thenAnswer(inv -> inv.getArgument(0));

        AccountBlockStatusResponse response = walletService.blockCustomerAccount(
                CUSTOMER_ID, SUPPORT_ID, "Suspicious burst activity"
        );

        assertThat(response.customerId()).isEqualTo(CUSTOMER_ID);
        assertThat(response.status()).isEqualTo(AccountStatus.BLOCKED);
        assertThat(response.manuallyBlocked()).isTrue();
        assertThat(response.action()).isEqualTo("BLOCKED");
        assertThat(response.reason()).isEqualTo("Suspicious burst activity");
        assertThat(response.performedByUserId()).isEqualTo(SUPPORT_ID);
        assertThat(customer.getStatus()).isEqualTo(AccountStatus.BLOCKED);
        assertThat(customer.isManuallyBlocked()).isTrue();

        verify(auditService).record(
                eq(SUPPORT_ID), eq("ACCOUNT_BLOCKED"), eq("ACCOUNT"), eq(CUSTOMER_ID),
                any(), any(), eq("Suspicious burst activity")
        );
        verify(ledgerEntryRepository, never()).save(any(LedgerEntry.class));
    }

    @Test
    void blockCustomerAccount_AlreadyBlocked_ThrowsBusinessConflict() {
        Customer customer = buildCustomer(CUSTOMER_ID, VerificationLevel.BASIC);
        customer.setStatus(AccountStatus.BLOCKED);
        customer.setManuallyBlocked(true);
        when(accountRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));

        assertThatThrownBy(() -> walletService.blockCustomerAccount(CUSTOMER_ID, SUPPORT_ID, "Duplicate block"))
                .isInstanceOf(BusinessConflictException.class)
                .hasMessageContaining("already blocked");

        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void blockCustomerAccount_BlankReasonOrNonCustomer_RejectsCleanly() {
        assertThatThrownBy(() -> walletService.blockCustomerAccount(CUSTOMER_ID, SUPPORT_ID, "   "))
                .isInstanceOf(InvalidRequestException.class);

        SupportAccount support = SupportAccount.builder()
                .id(SUPPORT_ID)
                .role(Role.SUPPORT)
                .fullName("Support")
                .phoneNumber("01112345678")
                .email("support@paylink.eg")
                .passwordHash("hashed")
                .build();
        when(accountRepository.findById(SUPPORT_ID)).thenReturn(Optional.of(support));

        assertThatThrownBy(() -> walletService.blockCustomerAccount(SUPPORT_ID, SUPPORT_ID, "Cannot block staff"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void unblockCustomerAccount_ClearsBothManualAndVelocityBlocksWithAuditLog() {
        Customer customer = buildCustomer(CUSTOMER_ID, VerificationLevel.BASIC);
        customer.setStatus(AccountStatus.BLOCKED);
        customer.setManuallyBlocked(true);
        customer.setBlockedUntil(Instant.now().plusSeconds(600));
        when(accountRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
        when(accountRepository.save(any(Customer.class))).thenAnswer(inv -> inv.getArgument(0));

        AccountBlockStatusResponse response = walletService.unblockCustomerAccount(
                CUSTOMER_ID, SUPPORT_ID, "Identity verified by customer support"
        );

        assertThat(response.status()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(response.manuallyBlocked()).isFalse();
        assertThat(response.blockedUntil()).isNull();
        assertThat(response.action()).isEqualTo("UNBLOCKED");
        assertThat(customer.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(customer.isManuallyBlocked()).isFalse();
        assertThat(customer.getBlockedUntil()).isNull();

        verify(auditService).record(
                eq(SUPPORT_ID), eq("ACCOUNT_UNBLOCKED"), eq("ACCOUNT"), eq(CUSTOMER_ID),
                any(), any(), eq("Identity verified by customer support")
        );
    }

    @Test
    void unblockCustomerAccount_ActiveUnblockedAccount_ThrowsBusinessConflict() {
        Customer customer = buildCustomer(CUSTOMER_ID, VerificationLevel.BASIC);
        when(accountRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));

        assertThatThrownBy(() -> walletService.unblockCustomerAccount(CUSTOMER_ID, SUPPORT_ID, "Not blocked"))
                .isInstanceOf(BusinessConflictException.class)
                .hasMessageContaining("not currently blocked");

        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    private void stubTopUpBounds() {
        when(configurationService.getDecimal(ConfigurationService.TOPUP_MIN_AMOUNT))
                .thenReturn(new BigDecimal("10.00"));
        when(configurationService.getDecimal(ConfigurationService.TOPUP_MAX_AMOUNT))
                .thenReturn(new BigDecimal("10000.00"));
    }

    private Customer buildCustomer(Long id, VerificationLevel level) {
        return Customer.builder()
                .id(id)
                .role(Role.CUSTOMER)
                .fullName("Omar Khaled")
                .phoneNumber("01012345678")
                .email("omar@example.com")
                .passwordHash("hashed")
                .preferredLanguage(PreferredLanguage.EN)
                .status(AccountStatus.ACTIVE)
                .verificationLevel(level)
                .createdAt(Instant.parse("2026-12-01T10:00:00Z"))
                .build();
    }

    private Wallet buildWallet(Long id, Long userId) {
        return Wallet.builder()
                .id(id)
                .userId(userId)
                .walletType(WalletType.CUSTOMER)
                .currency("EGP")
                .version(0L)
                .build();
    }

    private LedgerEntry buildEntry(Long id, TransactionType type, BigDecimal amount, Instant createdAt) {
        return LedgerEntry.builder()
                .id(id)
                .walletId(WALLET_ID)
                .performedByUserId(CUSTOMER_ID)
                .entryType(type)
                .balanceType(BalanceBucket.AVAILABLE)
                .topupMethod(type == TransactionType.TOP_UP ? TopUpMethod.CARD : null)
                .amount(amount)
                .reason("Ledger entry " + id)
                .createdAt(createdAt)
                .build();
    }
}
