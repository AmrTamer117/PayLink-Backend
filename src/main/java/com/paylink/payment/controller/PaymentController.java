package com.paylink.payment.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.common.config.OpenApiConfig;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PagedPaymentResponse;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.dto.SupportPaymentDetailResponse;
import com.paylink.payment.service.PaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Payments", description = "Bill inquiry, idempotent payment execution, customer history, and Support lookup")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class PaymentController {

    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final PaymentService paymentService;

    @PostMapping("/inquiries")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "Create a bill inquiry quote (5-minute TTL)",
            description = "Validates active biller/service & inputs, queries biller (or accepts top-up amount), "
                    + "computes PayLink service fee, and locks quote for INQUIRY_TTL_MINUTES."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Bill inquiry created"),
            @ApiResponse(responseCode = "400", description = "Invalid inputs or amount"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Customer role required"),
            @ApiResponse(responseCode = "404", description = "Active biller, service, or bill not found"),
            @ApiResponse(responseCode = "502", description = "Upstream biller integration error"),
            @ApiResponse(responseCode = "504", description = "Upstream biller timeout")
    })
    public ResponseEntity<BillInquiryResponse> createInquiry(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody CreateInquiryRequest request
    ) {
        BillInquiryResponse response = paymentService.createInquiry(principal.getUserId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/inquiries/{id}")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "Get a bill inquiry by ID",
            description = "Returns the customer's previously created bill inquiry quote."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Bill inquiry retrieved"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Inquiry belongs to another customer"),
            @ApiResponse(responseCode = "404", description = "Inquiry not found")
    })
    public ResponseEntity<BillInquiryResponse> getInquiry(
            @PathVariable Long id,
            @AuthenticationPrincipal CustomUserDetails principal
    ) {
        return ResponseEntity.ok(paymentService.getInquiry(principal.getUserId(), id));
    }

    @PostMapping("/payments")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "Execute an idempotent bill payment",
            description = "Requires Idempotency-Key header. Enforces inquiry TTL, full-amount payment (OQ-21), "
                    + "mandatory FR-18 single/daily limits, wallet hold, biller dispatch, and capture/release."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Payment processed or idempotently replayed"),
            @ApiResponse(responseCode = "400", description = "Missing Idempotency-Key, expired inquiry, or partial amount"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Blocked account or cross-customer inquiry"),
            @ApiResponse(responseCode = "404", description = "Inquiry, biller, or wallet not found"),
            @ApiResponse(responseCode = "409", description = "Idempotency-Key reused with different payload or inquiry consumed"),
            @ApiResponse(responseCode = "422", description = "FR-18 payment limit exceeded or insufficient wallet funds")
    })
    public ResponseEntity<PaymentResponse> createPayment(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Parameter(description = "Unique per-customer idempotency key", required = true)
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request
    ) {
        PaymentResponse response = paymentService.pay(principal.getUserId(), idempotencyKey, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/payments/me")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "List authenticated customer's payments",
            description = "Returns reverse-chronological paginated customer payments."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Paginated payments retrieved"),
            @ApiResponse(responseCode = "400", description = "Invalid pagination parameters"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Customer role required")
    })
    public ResponseEntity<PagedPaymentResponse> getMyPayments(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(paymentService.getCustomerPayments(principal.getUserId(), page, size));
    }

    @GetMapping("/support/payments/{reference}")
    @PreAuthorize("hasAnyRole('SUPPORT', 'ADMIN')")
    @Operation(
            summary = "Search full payment audit trail by reference (FR-20)",
            description = "Returns payment record, full PaymentTransition timeline with sanitized biller responses, "
                    + "and linked immutable LedgerEntry rows."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Full payment details retrieved"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Support or Admin role required"),
            @ApiResponse(responseCode = "404", description = "Payment reference not found")
    })
    public ResponseEntity<SupportPaymentDetailResponse> getSupportPaymentDetails(
            @PathVariable String reference
    ) {
        return ResponseEntity.ok(paymentService.getSupportPaymentDetails(reference));
    }
}
