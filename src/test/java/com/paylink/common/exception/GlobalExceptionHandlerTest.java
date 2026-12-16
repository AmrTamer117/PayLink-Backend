package com.paylink.common.exception;

import com.paylink.authentication.exception.DuplicateAccountException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Set;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new TestExceptionController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void validationError_Returns400WithFieldDetails() throws Exception {
        String invalidBody = """
                {
                  "meterNumber": "",
                  "amount": -10
                }
                """;

        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.meterNumber").isNotEmpty())
                .andExpect(jsonPath("$.details.amount").isNotEmpty());
    }

    @Test
    void invalidRequestException_Returns400() throws Exception {
        mockMvc.perform(get("/test/invalid-request"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("Amount must be positive"));
    }

    @Test
    void malformedJson_Returns400() throws Exception {
        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_JSON"));
    }

    @Test
    void badCredentialsException_Returns401() throws Exception {
        mockMvc.perform(get("/test/bad-credentials"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_FAILED"))
                .andExpect(jsonPath("$.message").value("Invalid phone number or password"));
    }

    @Test
    void accessDeniedException_Returns403() throws Exception {
        mockMvc.perform(get("/test/access-denied"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value("Access is denied"));
    }

    @Test
    void resourceNotFoundException_Returns404() throws Exception {
        mockMvc.perform(get("/test/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Payment REF-9999 not found"));
    }

    @Test
    void ledgerImmutableException_Returns405() throws Exception {
        mockMvc.perform(get("/test/ledger-immutable"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.status").value(405))
                .andExpect(jsonPath("$.errorCode").value("LEDGER_IMMUTABLE"))
                .andExpect(jsonPath("$.message").value("Ledger entries cannot be updated or deleted"));
    }

    @Test
    void duplicateAccountException_Returns409() throws Exception {
        mockMvc.perform(get("/test/duplicate-account"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_ACCOUNT"))
                .andExpect(jsonPath("$.message").value("Phone number already registered"));
    }

    @Test
    void invalidStateTransitionException_Returns409() throws Exception {
        mockMvc.perform(get("/test/invalid-transition"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.errorCode").value("INVALID_STATE_TRANSITION"))
                .andExpect(jsonPath("$.message").value("Cannot transition from UNKNOWN to REFUNDED"));
    }

    @Test
    void businessConflictException_Returns409WithCustomErrorCode() throws Exception {
        mockMvc.perform(get("/test/business-conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_CONFLICT"))
                .andExpect(jsonPath("$.message").value("Idempotency key reused with different payload"));
    }

    @Test
    void insufficientFundsException_Returns422() throws Exception {
        mockMvc.perform(get("/test/insufficient-funds"))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.status").value(422))
                .andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_FUNDS"))
                .andExpect(jsonPath("$.message").value("Insufficient available balance"));
    }

    @Test
    void paymentLimitExceededException_Returns422() throws Exception {
        mockMvc.perform(get("/test/limit-exceeded"))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.status").value(422))
                .andExpect(jsonPath("$.errorCode").value("PAYMENT_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.message").value("Exceeds daily limit of 5000.00 EGP"));
    }

    @Test
    void billerIntegrationException_BadGateway_Returns502() throws Exception {
        mockMvc.perform(get("/test/biller-error"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.errorCode").value("BILLER_INTEGRATION_ERROR"))
                .andExpect(jsonPath("$.message").value("AquaCo returned an unexpected XML error"));
    }

    @Test
    void billerIntegrationException_Timeout_Returns504() throws Exception {
        mockMvc.perform(get("/test/biller-timeout"))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.status").value(504))
                .andExpect(jsonPath("$.errorCode").value("BILLER_TIMEOUT"))
                .andExpect(jsonPath("$.message").value("ElectroCo timed out after 10 seconds"));
    }

    @Test
    void constraintViolationException_Returns400WithDetails() throws Exception {
        mockMvc.perform(get("/test/constraint-violation"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.pageSize").value("must be at most 100"));
    }

    @Test
    void businessConflictException_DefaultCode_Returns409() throws Exception {
        mockMvc.perform(get("/test/business-conflict-default"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.errorCode").value("BUSINESS_CONFLICT"))
                .andExpect(jsonPath("$.message").value("Account is already blocked"));
    }

    @Test
    void unexpectedException_Returns500WithoutLeakingInternals() throws Exception {
        mockMvc.perform(get("/test/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_SERVER_ERROR"))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred"));
    }

    record SampleRequest(
            @NotBlank(message = "Meter number is required") String meterNumber,
            @Positive(message = "Amount must be positive") BigDecimal amount
    ) {
    }

    @RestController
    @RequestMapping("/test")
    static class TestExceptionController {

        @PostMapping("/validate")
        String validate(@Valid @RequestBody SampleRequest request) {
            return request.meterNumber();
        }

        @GetMapping("/invalid-request")
        void invalidRequest() {
            throw new InvalidRequestException("Amount must be positive");
        }

        @GetMapping("/bad-credentials")
        void badCredentials() {
            throw new BadCredentialsException("Bad credentials");
        }

        @GetMapping("/access-denied")
        void accessDenied() {
            throw new AccessDeniedException("Forbidden");
        }

        @GetMapping("/not-found")
        void notFound() {
            throw new ResourceNotFoundException("Payment REF-9999 not found");
        }

        @GetMapping("/ledger-immutable")
        void ledgerImmutable() {
            throw new LedgerImmutableException("Ledger entries cannot be updated or deleted");
        }

        @GetMapping("/duplicate-account")
        void duplicateAccount() {
            throw new DuplicateAccountException("Phone number already registered");
        }

        @GetMapping("/invalid-transition")
        void invalidTransition() {
            throw new InvalidStateTransitionException("Cannot transition from UNKNOWN to REFUNDED");
        }

        @GetMapping("/business-conflict")
        void businessConflict() {
            throw new BusinessConflictException(
                    "IDEMPOTENCY_CONFLICT",
                    "Idempotency key reused with different payload"
            );
        }

        @GetMapping("/insufficient-funds")
        void insufficientFunds() {
            throw new InsufficientFundsException("Insufficient available balance");
        }

        @GetMapping("/limit-exceeded")
        void limitExceeded() {
            throw new PaymentLimitExceededException("Exceeds daily limit of 5000.00 EGP");
        }

        @GetMapping("/biller-error")
        void billerError() {
            throw new BillerIntegrationException("AquaCo returned an unexpected XML error");
        }

        @GetMapping("/biller-timeout")
        void billerTimeout() {
            throw BillerIntegrationException.timeout("ElectroCo timed out after 10 seconds");
        }

        @GetMapping("/constraint-violation")
        void constraintViolation() {
            ConstraintViolation<?> violation = Mockito.mock(ConstraintViolation.class);
            Path path = Mockito.mock(Path.class);
            Mockito.when(path.toString()).thenReturn("pageSize");
            Mockito.when(violation.getPropertyPath()).thenReturn(path);
            Mockito.when(violation.getMessage()).thenReturn("must be at most 100");
            throw new ConstraintViolationException(Set.of(violation));
        }

        @GetMapping("/business-conflict-default")
        void businessConflictDefault() {
            throw new BusinessConflictException("Account is already blocked");
        }

        @GetMapping("/unexpected")
        void unexpected() {
            throw new RuntimeException("Database password leaked detail");
        }
    }
}
