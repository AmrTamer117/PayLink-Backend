package com.paylink.reconciliation.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.common.config.OpenApiConfig;
import com.paylink.reconciliation.dto.ReconciliationItemResponse;
import com.paylink.reconciliation.dto.ReconciliationReportResponse;
import com.paylink.reconciliation.dto.ReviewReconciliationItemRequest;
import com.paylink.reconciliation.dto.RunReconciliationRequest;
import com.paylink.reconciliation.dto.SettlementFileResponse;
import com.paylink.reconciliation.model.SettlementFile;
import com.paylink.reconciliation.model.SettlementFileStatus;
import com.paylink.reconciliation.service.ReconciliationService;
import io.swagger.v3.oas.annotations.Operation;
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
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/reconciliation")
@RequiredArgsConstructor
@Tag(
        name = "Reconciliation",
        description = "Daily biller settlement ingestion, reconciliation reports, and Support discrepancy review"
)
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class ReconciliationController {

    private static final int UNPROCESSABLE_STATUS = 422;

    private final ReconciliationService reconciliationService;

    @PostMapping("/run")
    @PreAuthorize("hasAnyRole('SUPPORT', 'ADMIN')")
    @Operation(
            summary = "Submit a biller settlement file and trigger reconciliation (FR-26)",
            description = "Parses the settlement file through the biller adapter, persists the SettlementFile, "
                    + "and publishes ReconciliationRequestedEvent to Kafka after commit. Malformed files are "
                    + "persisted as FAILED without changing any payment or wallet state (OQ-59)."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "Settlement file accepted and queued for reconciliation"),
            @ApiResponse(responseCode = "400", description = "Invalid request parameters"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Support or Admin role required"),
            @ApiResponse(responseCode = "404", description = "Active biller not found"),
            @ApiResponse(responseCode = "422", description = "Malformed settlement file persisted with status FAILED")
    })
    public ResponseEntity<SettlementFileResponse> runReconciliation(
            @Valid @RequestBody RunReconciliationRequest request
    ) {
        SettlementFile file = reconciliationService.submitSettlement(
                request.billerId(),
                request.businessDate(),
                request.content(),
                request.fileName(),
                request.fileType()
        );
        int status = (file.getStatus() == SettlementFileStatus.FAILED)
                ? UNPROCESSABLE_STATUS
                : HttpStatus.ACCEPTED.value();
        return ResponseEntity.status(status).body(SettlementFileResponse.from(file));
    }

    @GetMapping("/reports")
    @PreAuthorize("hasAnyRole('SUPPORT', 'ADMIN')")
    @Operation(
            summary = "List daily reconciliation reports (FR-26)",
            description = "Returns all saved reconciliation reports ordered newest-first with their discrepancy items."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Reconciliation reports retrieved"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Support or Admin role required")
    })
    public ResponseEntity<List<ReconciliationReportResponse>> listReports() {
        return ResponseEntity.ok(reconciliationService.listReports());
    }

    @GetMapping("/reports/{id}")
    @PreAuthorize("hasAnyRole('SUPPORT', 'ADMIN')")
    @Operation(
            summary = "Get a reconciliation report by ID (FR-26)",
            description = "Returns a single reconciliation report and its discrepancy items."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Reconciliation report retrieved"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Support or Admin role required"),
            @ApiResponse(responseCode = "404", description = "Reconciliation report not found")
    })
    public ResponseEntity<ReconciliationReportResponse> getReport(@PathVariable Long id) {
        return ResponseEntity.ok(reconciliationService.getReport(id));
    }

    @PatchMapping("/items/{itemId}/review")
    @PreAuthorize("hasAnyRole('SUPPORT', 'ADMIN')")
    @Operation(
            summary = "Mark a reconciliation discrepancy item as reviewed (OQ-58, NFR-07)",
            description = "Marks an OPEN discrepancy item as REVIEWED, recording the authenticated Support/Admin "
                    + "reviewer, note, timestamp, and an audit log entry without changing wallet or payment state."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Reconciliation item marked REVIEWED"),
            @ApiResponse(responseCode = "400", description = "Missing or invalid review note"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Support or Admin role required"),
            @ApiResponse(responseCode = "404", description = "Reconciliation item not found"),
            @ApiResponse(responseCode = "409", description = "Reconciliation item has already been reviewed")
    })
    public ResponseEntity<ReconciliationItemResponse> reviewItem(
            @PathVariable Long itemId,
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody ReviewReconciliationItemRequest request
    ) {
        ReconciliationItemResponse response = reconciliationService.reviewItem(
                itemId,
                principal.getUserId(),
                request.reviewNote()
        );
        return ResponseEntity.ok(response);
    }
}
