package com.paylink.fee.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.common.config.OpenApiConfig;
import com.paylink.fee.dto.CreatePromotionRequest;
import com.paylink.fee.dto.PromotionResponse;
import com.paylink.fee.service.FeeService;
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
@Tag(name = "Promotions", description = "Admin promotional zero-fee campaign windows")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class AdminPromotionController {

    private final FeeService feeService;

    @PostMapping
    @Operation(
            summary = "Create a zero-fee promotional window for a biller",
            description = "Creates an active or scheduled promotional fee waiver (0.00 EGP service fee) for a biller."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Promotion created successfully"),
            @ApiResponse(responseCode = "400", description = "Invalid promotion payload or date range"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Admin role required"),
            @ApiResponse(responseCode = "404", description = "Biller not found")
    })
    public ResponseEntity<PromotionResponse> createPromotion(
            @Valid @RequestBody CreatePromotionRequest request,
            Authentication authentication,
            @Parameter(description = "Optional fallback admin user ID header when principal lacks userId")
            @RequestHeader(value = "X-Admin-User-Id", required = false) Long headerUserId) {
        Long adminUserId = resolveUserId(authentication, headerUserId);
        PromotionResponse response = feeService.createPromotion(request, adminUserId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping
    @Operation(
            summary = "List all promotions",
            description = "Returns all configured promotional fee-waiver windows across billers."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Promotions retrieved"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Admin role required")
    })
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
