package com.paylink.notification.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.common.config.OpenApiConfig;
import com.paylink.notification.dto.NotificationResponse;
import com.paylink.notification.service.NotificationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Tag(name = "Notifications", description = "Customer notification receipts and delivery statuses")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class NotificationController {

    private final NotificationService notificationService;

    @GetMapping("/api/v1/notifications/me")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "List the authenticated customer's notification receipts and delivery statuses",
            description = "Returns SMS, PUSH, and EMAIL delivery receipts in EN or AR owned by the authenticated customer."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Notification receipts retrieved"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Customer role required")
    })
    public ResponseEntity<List<NotificationResponse>> getMyNotifications(
            @AuthenticationPrincipal CustomUserDetails principal) {
        List<NotificationResponse> responses = notificationService
                .getNotificationsForUser(principal.getUserId())
                .stream()
                .map(NotificationResponse::from)
                .toList();
        return ResponseEntity.ok(responses);
    }
}
