package com.paylink.payment.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PagedPaymentResponse;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.dto.SupportPaymentDetailResponse;
import com.paylink.payment.service.PaymentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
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
public class PaymentController {

    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final PaymentService paymentService;

    @PostMapping("/inquiries")
    public ResponseEntity<BillInquiryResponse> createInquiry(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody CreateInquiryRequest request
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @GetMapping("/inquiries/{id}")
    public ResponseEntity<BillInquiryResponse> getInquiry(
            @PathVariable Long id,
            @AuthenticationPrincipal CustomUserDetails principal
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @PostMapping("/payments")
    public ResponseEntity<PaymentResponse> createPayment(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @GetMapping("/payments/me")
    public ResponseEntity<PagedPaymentResponse> getMyPayments(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @GetMapping("/support/payments/{reference}")
    public ResponseEntity<SupportPaymentDetailResponse> getSupportPaymentDetails(
            @PathVariable String reference
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
