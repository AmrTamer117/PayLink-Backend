package com.paylink.fee.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.fee.dto.CreatePromotionRequest;
import com.paylink.fee.dto.PromotionResponse;
import com.paylink.fee.service.FeeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/promotions")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminPromotionController {

    private final FeeService feeService;

    @PostMapping
    public ResponseEntity<PromotionResponse> createPromotion(
            @Valid @RequestBody CreatePromotionRequest request,
            Authentication authentication,
            @RequestHeader(value = "X-Admin-User-Id", required = false) Long headerUserId) {
        Long adminUserId = resolveUserId(authentication, headerUserId);
        PromotionResponse response = feeService.createPromotion(request, adminUserId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping
    public ResponseEntity<List<PromotionResponse>> getPromotions() {
        return ResponseEntity.ok(feeService.getAllPromotions());
    }

    private Long resolveUserId(Authentication authentication, Long headerUserId) {
        if (authentication != null && authentication.getPrincipal() != null) {
            Object principal = authentication.getPrincipal();
            if (principal instanceof CustomUserDetails userDetails) {
                return userDetails.getUserId();
            }
            try {
                Method getId = principal.getClass().getMethod("getId");
                Object id = getId.invoke(principal);
                if (id instanceof Long longId) {
                    return longId;
                }
            } catch (ReflectiveOperationException ignored) {
                // Fall back to authentication name or header if custom principal lacks getId()
            }
            try {
                return Long.parseLong(authentication.getName());
            } catch (NumberFormatException ignored) {
                // Name is phone/email rather than numeric ID
            }
        }
        return headerUserId;
    }
}
