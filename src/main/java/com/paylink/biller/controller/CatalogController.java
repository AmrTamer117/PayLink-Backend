package com.paylink.biller.controller;

import com.paylink.biller.dto.request.CreateBillerRequest;
import com.paylink.biller.dto.request.CreateServiceRequest;
import com.paylink.biller.dto.request.UpdateBillerRequest;
import com.paylink.biller.dto.response.BillerDetailResponse;
import com.paylink.biller.dto.response.CategorizedBillersResponse;
import com.paylink.biller.dto.response.ServiceResponse;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.config.OpenApiConfig;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "Biller Catalog", description = "Customer catalog browsing and Admin biller/service management")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class CatalogController {

    private final CatalogService catalogService;

    // =========================================================================
    // Customer Endpoints (FR-7)
    // =========================================================================

    @GetMapping("/api/v1/billers")
    @Operation(
            summary = "List active billers grouped and optionally filtered by category",
            description = "Requires any authenticated JWT role. Returns active billers grouped by category and as a flat list."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Active billers retrieved"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token")
    })
    public ResponseEntity<CategorizedBillersResponse> listActiveBillers(
            @RequestParam(required = false) String category) {
        return ResponseEntity.ok(catalogService.listActiveBillers(category));
    }

    @GetMapping("/api/v1/billers/{id}")
    @Operation(
            summary = "Get active biller details with active services and ordered input fields",
            description = "Requires any authenticated JWT role. Returns active services and dynamic form input metadata."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Biller details retrieved"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "404", description = "Active biller not found")
    })
    public ResponseEntity<BillerDetailResponse> getActiveBiller(@PathVariable Long id) {
        return ResponseEntity.ok(catalogService.getActiveBillerDetails(id));
    }

    // =========================================================================
    // Admin Endpoints (FR-6, FR-25)
    // =========================================================================

    @PostMapping("/api/v1/admin/billers")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Create a new biller", description = "Admin only. Creates a new active biller and optional services.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Biller created successfully"),
            @ApiResponse(responseCode = "400", description = "Invalid biller payload"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Admin role required"),
            @ApiResponse(responseCode = "409", description = "Biller code already exists")
    })
    public ResponseEntity<BillerDetailResponse> createBiller(
            @Valid @RequestBody CreateBillerRequest request) {
        BillerDetailResponse created = catalogService.createBiller(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/api/v1/admin/billers/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Update an existing biller", description = "Admin only. Updates biller metadata.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Biller updated successfully"),
            @ApiResponse(responseCode = "400", description = "Invalid biller payload"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Admin role required"),
            @ApiResponse(responseCode = "404", description = "Biller not found"),
            @ApiResponse(responseCode = "409", description = "Duplicate biller code conflict")
    })
    public ResponseEntity<BillerDetailResponse> updateBiller(
            @PathVariable Long id,
            @Valid @RequestBody UpdateBillerRequest request) {
        return ResponseEntity.ok(catalogService.updateBiller(id, request));
    }

    @PatchMapping("/api/v1/admin/billers/{id}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Disable a biller and its active services", description = "Admin only.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Biller disabled"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Admin role required"),
            @ApiResponse(responseCode = "404", description = "Biller not found")
    })
    public ResponseEntity<BillerDetailResponse> disableBiller(
            @PathVariable Long id,
            @RequestParam(required = false) String reason) {
        return ResponseEntity.ok(catalogService.disableBiller(id, reason));
    }

    @PostMapping("/api/v1/admin/billers/{billerId}/services")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Add a service with input field definitions to an active biller", description = "Admin only.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Service created successfully"),
            @ApiResponse(responseCode = "400", description = "Invalid service or amount range"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Admin role required"),
            @ApiResponse(responseCode = "404", description = "Biller not found"),
            @ApiResponse(responseCode = "409", description = "Service conflict")
    })
    public ResponseEntity<ServiceResponse> addService(
            @PathVariable Long billerId,
            @Valid @RequestBody CreateServiceRequest request) {
        ServiceResponse created = catalogService.addService(billerId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PatchMapping("/api/v1/admin/services/{serviceId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Disable an active service", description = "Admin only.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Service disabled"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "403", description = "Admin role required"),
            @ApiResponse(responseCode = "404", description = "Service not found")
    })
    public ResponseEntity<ServiceResponse> disableService(
            @PathVariable Long serviceId,
            @RequestParam(required = false) String reason) {
        return ResponseEntity.ok(catalogService.disableService(serviceId, reason));
    }
}