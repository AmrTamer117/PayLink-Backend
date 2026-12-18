package com.paylink.wallet.controller;

import com.paylink.authentication.controller.AuthController;
import com.paylink.authentication.dto.LoginRequest;
import com.paylink.authentication.dto.RegisterRequest;
import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.GlobalExceptionHandler;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.wallet.dto.AccountBlockRequest;
import com.paylink.wallet.dto.AccountBlockStatusResponse;
import com.paylink.wallet.dto.AccountProfileResponse;
import com.paylink.wallet.dto.AgentCashTopUpRequest;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.LedgerEntryResponse;
import com.paylink.wallet.dto.PagedTransactionHistoryResponse;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.dto.WalletBalanceDto;
import com.paylink.wallet.exception.CardAuthorizationException;
import com.paylink.wallet.model.AccountStatus;
import com.paylink.wallet.model.Agent;
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.SupportAccount;
import com.paylink.wallet.model.TopUpMethod;
import com.paylink.wallet.model.TransactionType;
import com.paylink.wallet.model.VerificationLevel;
import com.paylink.wallet.model.WalletType;
import com.paylink.wallet.service.WalletService;
import io.swagger.v3.oas.annotations.Operation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class WalletControllerTest {

    private static final Long CUSTOMER_ID = 42L;
    private static final Long OTHER_CUSTOMER_ID = 84L;
    private static final Long SUPPORT_ID = 99L;
    private static final Long AGENT_ID = 77L;

    @Mock
    private WalletService walletService;

    private MockMvc mockMvc;
    private CustomUserDetails currentPrincipal;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        currentPrincipal = customerPrincipal(CUSTOMER_ID);

        HandlerMethodArgumentResolver principalResolver = new HandlerMethodArgumentResolver() {
            @Override
            public boolean supportsParameter(MethodParameter parameter) {
                return parameter.hasParameterAnnotation(AuthenticationPrincipal.class)
                        && CustomUserDetails.class.isAssignableFrom(parameter.getParameterType());
            }

            @Override
            public Object resolveArgument(
                    MethodParameter parameter,
                    ModelAndViewContainer mavContainer,
                    NativeWebRequest webRequest,
                    WebDataBinderFactory binderFactory
            ) {
                return currentPrincipal;
            }
        };

        AccountController accountController = new AccountController(walletService);
        WalletController walletController = new WalletController(walletService);

        mockMvc = MockMvcBuilders.standaloneSetup(accountController, walletController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(principalResolver)
                .setValidator(validator)
                .build();
    }

    // =========================================================================
    // @PreAuthorize Security Metadata Checks
    // =========================================================================

    @Test
    void endpoints_HaveExpectedPreAuthorizeRoleRules() throws NoSuchMethodException {
        assertPreAuthorize(
                AccountController.class.getMethod("getMyProfile", CustomUserDetails.class),
                "isAuthenticated()"
        );
        assertPreAuthorize(
                AccountController.class.getMethod(
                        "blockCustomerAccount", Long.class, CustomUserDetails.class, AccountBlockRequest.class
                ),
                "hasAnyRole('SUPPORT', 'ADMIN')"
        );
        assertPreAuthorize(
                AccountController.class.getMethod(
                        "unblockCustomerAccount", Long.class, CustomUserDetails.class, AccountBlockRequest.class
                ),
                "hasAnyRole('SUPPORT', 'ADMIN')"
        );
        assertPreAuthorize(
                WalletController.class.getMethod("getMyWallet", CustomUserDetails.class),
                "hasRole('CUSTOMER')"
        );
        assertPreAuthorize(
                WalletController.class.getMethod(
                        "getMyTransactions",
                        CustomUserDetails.class, int.class, int.class,
                        TransactionType.class, Instant.class, Instant.class
                ),
                "hasRole('CUSTOMER')"
        );
        assertPreAuthorize(
                WalletController.class.getMethod("getCustomerWallet", Long.class, CustomUserDetails.class),
                "hasAnyRole('CUSTOMER', 'SUPPORT')"
        );
        assertPreAuthorize(
                WalletController.class.getMethod("topUpByCard", CustomUserDetails.class, CardTopUpRequest.class),
                "hasRole('CUSTOMER')"
        );
        assertPreAuthorize(
                WalletController.class.getMethod(
                        "topUpByAgentCash", Long.class, CustomUserDetails.class, AgentCashTopUpRequest.class
                ),
                "hasRole('AGENT')"
        );
    }

    // =========================================================================
    // GET /api/v1/accounts/me
    // =========================================================================

    @Test
    void getMyProfile_AuthenticatedCustomer_Returns200WithVerificationAndDailyLimit() throws Exception {
        AccountProfileResponse response = new AccountProfileResponse(
                CUSTOMER_ID,
                "Omar Khaled",
                "01012345678",
                "omar@example.com",
                Role.CUSTOMER,
                PreferredLanguage.EN,
                AccountStatus.ACTIVE,
                VerificationLevel.BASIC,
                new BigDecimal("5000.00"),
                10L,
                Instant.parse("2026-12-01T10:00:00Z")
        );
        when(walletService.getAccountProfile(CUSTOMER_ID)).thenReturn(response);

        mockMvc.perform(get("/api/v1/accounts/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(42))
                .andExpect(jsonPath("$.verificationLevel").value("BASIC"))
                .andExpect(jsonPath("$.dailyLimit").value(5000.00))
                .andExpect(jsonPath("$.walletId").value(10));
    }

    // =========================================================================
    // GET /api/v1/wallets/me
    // =========================================================================

    @Test
    void getMyWallet_Customer_Returns200WithAvailableAndHeldBalances() throws Exception {
        WalletBalanceDto balance = new WalletBalanceDto(
                10L, CUSTOMER_ID, WalletType.CUSTOMER, "EGP",
                new BigDecimal("750.25"), new BigDecimal("120.00")
        );
        when(walletService.getBalanceByUserId(CUSTOMER_ID)).thenReturn(balance);

        mockMvc.perform(get("/api/v1/wallets/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.walletId").value(10))
                .andExpect(jsonPath("$.currency").value("EGP"))
                .andExpect(jsonPath("$.availableBalance").value(750.25))
                .andExpect(jsonPath("$.heldBalance").value(120.00));
    }

    // =========================================================================
    // GET /api/v1/wallets/me/transactions
    // =========================================================================

    @Test
    void getMyTransactions_WithFilters_Returns200AndPaginatedHistory() throws Exception {
        Instant from = Instant.parse("2026-12-01T00:00:00Z");
        Instant to = Instant.parse("2026-12-16T23:59:59Z");
        LedgerEntryResponse item = new LedgerEntryResponse(
                101L, 10L, null, TransactionType.TOP_UP, BalanceBucket.AVAILABLE,
                TopUpMethod.CARD, new BigDecimal("200.00"), "Card top-up ****4242",
                Instant.parse("2026-12-15T10:00:00Z")
        );
        PagedTransactionHistoryResponse history = new PagedTransactionHistoryResponse(
                List.of(item), 0, 20, 1L, 1, false, false
        );
        when(walletService.getTransactionHistory(CUSTOMER_ID, TransactionType.TOP_UP, from, to, 0, 20))
                .thenReturn(history);

        mockMvc.perform(get("/api/v1/wallets/me/transactions")
                        .param("entryType", "TOP_UP")
                        .param("from", "2026-12-01T00:00:00Z")
                        .param("to", "2026-12-16T23:59:59Z")
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].entryId").value(101))
                .andExpect(jsonPath("$.content[0].entryType").value("TOP_UP"))
                .andExpect(jsonPath("$.content[0].amount").value(200.00))
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void getMyTransactions_InvalidPageSize_Returns400() throws Exception {
        when(walletService.getTransactionHistory(CUSTOMER_ID, null, null, null, 0, 150))
                .thenThrow(new InvalidRequestException("Page size must be between 1 and 100"));

        mockMvc.perform(get("/api/v1/wallets/me/transactions")
                        .param("size", "150"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
    }

    // =========================================================================
    // GET /api/v1/wallets/{customerId}
    // =========================================================================

    @Test
    void getCustomerWallet_AnotherCustomer_Returns403Forbidden() throws Exception {
        when(walletService.getBalanceForActor(OTHER_CUSTOMER_ID, CUSTOMER_ID, Role.CUSTOMER))
                .thenThrow(new AccessDeniedException("Customers can only view their own wallet"));

        mockMvc.perform(get("/api/v1/wallets/{customerId}", OTHER_CUSTOMER_ID))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    @Test
    void getCustomerWallet_SupportReadOnly_Returns200WithCustomerBalance() throws Exception {
        currentPrincipal = supportPrincipal(SUPPORT_ID);
        WalletBalanceDto balance = new WalletBalanceDto(
                20L, OTHER_CUSTOMER_ID, WalletType.CUSTOMER, "EGP",
                new BigDecimal("430.00"), new BigDecimal("0.00")
        );
        when(walletService.getBalanceForActor(OTHER_CUSTOMER_ID, SUPPORT_ID, Role.SUPPORT))
                .thenReturn(balance);

        mockMvc.perform(get("/api/v1/wallets/{customerId}", OTHER_CUSTOMER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(84))
                .andExpect(jsonPath("$.availableBalance").value(430.00));
    }

    // =========================================================================
    // POST /api/v1/wallets/me/top-up/card
    // =========================================================================

    @Test
    void topUpByCard_ValidPayload_Returns201Created() throws Exception {
        TopUpResponse response = new TopUpResponse(
                501L, 10L, new BigDecimal("250.00"), TopUpMethod.CARD,
                new BigDecimal("350.00"), new BigDecimal("0.00"), "EGP",
                Instant.parse("2026-12-16T16:00:00Z")
        );
        when(walletService.topUpByCard(eq(CUSTOMER_ID), any(CardTopUpRequest.class)))
                .thenReturn(response);

        String body = """
                {
                  "amount": 250.00,
                  "cardNumber": "4111111111114242",
                  "simulateFailure": false
                }
                """;

        mockMvc.perform(post("/api/v1/wallets/me/top-up/card")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.entryId").value(501))
                .andExpect(jsonPath("$.topupMethod").value("CARD"))
                .andExpect(jsonPath("$.availableBalance").value(350.00));
    }

    @Test
    void topUpByCard_FailedCardAuth_Returns422Unprocessable() throws Exception {
        when(walletService.topUpByCard(eq(CUSTOMER_ID), any(CardTopUpRequest.class)))
                .thenThrow(new CardAuthorizationException("Card authorization declined by issuer"));

        String body = """
                {
                  "amount": 100.00,
                  "cardNumber": "4111111111110000"
                }
                """;

        mockMvc.perform(post("/api/v1/wallets/me/top-up/card")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.errorCode").value("CARD_AUTHORIZATION_FAILED"));
    }

    @Test
    void topUpByCard_InvalidCardFormat_Returns400ValidationError() throws Exception {
        String body = """
                {
                  "amount": 100.00,
                  "cardNumber": "abc"
                }
                """;

        mockMvc.perform(post("/api/v1/wallets/me/top-up/card")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.cardNumber").exists());
    }

    // =========================================================================
    // POST /api/v1/agent/wallets/{customerId}/top-up/cash
    // =========================================================================

    @Test
    void topUpByAgentCash_ValidPayload_Returns201Created() throws Exception {
        currentPrincipal = agentPrincipal(AGENT_ID);
        TopUpResponse response = new TopUpResponse(
                601L, 10L, new BigDecimal("500.00"), TopUpMethod.AGENT_CASH,
                new BigDecimal("550.00"), new BigDecimal("0.00"), "EGP",
                Instant.parse("2026-12-16T16:15:00Z")
        );
        when(walletService.topUpByAgentCash(eq(AGENT_ID), eq(CUSTOMER_ID), any(AgentCashTopUpRequest.class)))
                .thenReturn(response);

        String body = """
                {
                  "amount": 500.00,
                  "reason": "Cash deposit at Maadi kiosk"
                }
                """;

        mockMvc.perform(post("/api/v1/agent/wallets/{customerId}/top-up/cash", CUSTOMER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.entryId").value(601))
                .andExpect(jsonPath("$.topupMethod").value("AGENT_CASH"))
                .andExpect(jsonPath("$.availableBalance").value(550.00));
    }

    @Test
    void topUpByAgentCash_UnknownCustomer_Returns404NotFound() throws Exception {
        currentPrincipal = agentPrincipal(AGENT_ID);
        when(walletService.topUpByAgentCash(eq(AGENT_ID), eq(999L), any(AgentCashTopUpRequest.class)))
                .thenThrow(new ResourceNotFoundException("Customer not found: 999"));

        String body = """
                {
                  "amount": 200.00,
                  "reason": "Cash deposit"
                }
                """;

        mockMvc.perform(post("/api/v1/agent/wallets/{customerId}/top-up/cash", 999L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void authAccountAndWalletEndpoints_AllEightHaveOpenApiOperationAnnotations() throws NoSuchMethodException {
        List<Method> endpoints = List.of(
                AuthController.class.getMethod("register", RegisterRequest.class),
                AuthController.class.getMethod("login", LoginRequest.class),
                AccountController.class.getMethod("getMyProfile", CustomUserDetails.class),
                WalletController.class.getMethod("getMyWallet", CustomUserDetails.class),
                WalletController.class.getMethod(
                        "getMyTransactions",
                        CustomUserDetails.class, int.class, int.class,
                        TransactionType.class, Instant.class, Instant.class
                ),
                WalletController.class.getMethod("getCustomerWallet", Long.class, CustomUserDetails.class),
                WalletController.class.getMethod("topUpByCard", CustomUserDetails.class, CardTopUpRequest.class),
                WalletController.class.getMethod(
                        "topUpByAgentCash", Long.class, CustomUserDetails.class, AgentCashTopUpRequest.class
                )
        );

        assertThat(endpoints).hasSize(8);
        for (Method endpoint : endpoints) {
            Operation op = endpoint.getAnnotation(Operation.class);
            assertThat(op)
                    .as("Endpoint %s.%s must be documented with @Operation",
                            endpoint.getDeclaringClass().getSimpleName(), endpoint.getName())
                    .isNotNull();
            assertThat(op.summary()).isNotBlank();
        }
    }

    @Test
    void getCustomerWallet_CustomerOwner_Returns200() throws Exception {
        WalletBalanceDto balance = new WalletBalanceDto(
                10L, CUSTOMER_ID, WalletType.CUSTOMER, "EGP",
                new BigDecimal("500.00"), new BigDecimal("50.00")
        );
        when(walletService.getBalanceForActor(CUSTOMER_ID, CUSTOMER_ID, Role.CUSTOMER))
                .thenReturn(balance);

        mockMvc.perform(get("/api/v1/wallets/{customerId}", CUSTOMER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(42))
                .andExpect(jsonPath("$.availableBalance").value(500.00));
    }

    @Test
    void topUpByCard_OutOfBoundsAmount_Returns400InvalidRequest() throws Exception {
        when(walletService.topUpByCard(eq(CUSTOMER_ID), any(CardTopUpRequest.class)))
                .thenThrow(new InvalidRequestException("Top-up amount must be between 10.00 and 10000.00 EGP"));

        String body = """
                {
                  "amount": 5.00,
                  "cardNumber": "4111111111114242"
                }
                """;

        mockMvc.perform(post("/api/v1/wallets/me/top-up/card")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
    }

    @Test
    void topUpByAgentCash_MissingAmount_Returns400ValidationError() throws Exception {
        currentPrincipal = agentPrincipal(AGENT_ID);
        String body = """
                {
                  "reason": "Missing amount"
                }
                """;

        mockMvc.perform(post("/api/v1/agent/wallets/{customerId}/top-up/cash", CUSTOMER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.amount").exists());
    }

    @Test
    void blockCustomerAccount_ValidSupportRequest_Returns200WithBlockedStatus() throws Exception {
        currentPrincipal = supportPrincipal(SUPPORT_ID);
        AccountBlockStatusResponse response = new AccountBlockStatusResponse(
                CUSTOMER_ID,
                "Omar Khaled",
                "01012345678",
                AccountStatus.BLOCKED,
                true,
                null,
                "BLOCKED",
                "Suspicious burst activity",
                SUPPORT_ID,
                Instant.parse("2026-12-18T19:30:00Z")
        );
        when(walletService.blockCustomerAccount(CUSTOMER_ID, SUPPORT_ID, "Suspicious burst activity"))
                .thenReturn(response);

        mockMvc.perform(patch("/api/v1/support/accounts/{customerId}/block", CUSTOMER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"Suspicious burst activity\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerId").value(42))
                .andExpect(jsonPath("$.status").value("BLOCKED"))
                .andExpect(jsonPath("$.manuallyBlocked").value(true))
                .andExpect(jsonPath("$.action").value("BLOCKED"));
    }

    @Test
    void blockCustomerAccount_BlankReason_Returns400ValidationError() throws Exception {
        currentPrincipal = supportPrincipal(SUPPORT_ID);

        mockMvc.perform(patch("/api/v1/support/accounts/{customerId}/block", CUSTOMER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.reason").exists());
    }

    @Test
    void blockCustomerAccount_AlreadyBlocked_Returns409Conflict() throws Exception {
        currentPrincipal = supportPrincipal(SUPPORT_ID);
        when(walletService.blockCustomerAccount(CUSTOMER_ID, SUPPORT_ID, "Repeated attempt"))
                .thenThrow(new BusinessConflictException("ACCOUNT_ALREADY_BLOCKED", "Account is already blocked"));

        mockMvc.perform(patch("/api/v1/support/accounts/{customerId}/block", CUSTOMER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"Repeated attempt\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("ACCOUNT_ALREADY_BLOCKED"));
    }

    @Test
    void unblockCustomerAccount_ValidSupportRequest_Returns200WithActiveStatus() throws Exception {
        currentPrincipal = supportPrincipal(SUPPORT_ID);
        AccountBlockStatusResponse response = new AccountBlockStatusResponse(
                CUSTOMER_ID,
                "Omar Khaled",
                "01012345678",
                AccountStatus.ACTIVE,
                false,
                null,
                "UNBLOCKED",
                "Verified with customer",
                SUPPORT_ID,
                Instant.parse("2026-12-18T19:35:00Z")
        );
        when(walletService.unblockCustomerAccount(CUSTOMER_ID, SUPPORT_ID, "Verified with customer"))
                .thenReturn(response);

        mockMvc.perform(patch("/api/v1/support/accounts/{customerId}/unblock", CUSTOMER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"Verified with customer\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerId").value(42))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.manuallyBlocked").value(false))
                .andExpect(jsonPath("$.action").value("UNBLOCKED"));
    }

    private void assertPreAuthorize(Method method, String expectedExpression) {
        PreAuthorize annotation = method.getAnnotation(PreAuthorize.class);
        assertThat(annotation)
                .as("Method %s.%s must be annotated with @PreAuthorize",
                        method.getDeclaringClass().getSimpleName(), method.getName())
                .isNotNull();
        assertThat(annotation.value()).isEqualTo(expectedExpression);
    }

    private CustomUserDetails customerPrincipal(Long id) {
        return new CustomUserDetails(Customer.builder()
                .id(id)
                .role(Role.CUSTOMER)
                .fullName("Omar Khaled")
                .phoneNumber("01012345678")
                .email("omar@example.com")
                .passwordHash("hashed")
                .build());
    }

    private CustomUserDetails supportPrincipal(Long id) {
        return new CustomUserDetails(SupportAccount.builder()
                .id(id)
                .role(Role.SUPPORT)
                .fullName("Support User")
                .phoneNumber("01112345678")
                .email("support@paylink.eg")
                .passwordHash("hashed")
                .build());
    }

    private CustomUserDetails agentPrincipal(Long id) {
        return new CustomUserDetails(Agent.builder()
                .id(id)
                .role(Role.AGENT)
                .fullName("Agent User")
                .phoneNumber("01212345678")
                .email("agent@paylink.eg")
                .passwordHash("hashed")
                .build());
    }
}
