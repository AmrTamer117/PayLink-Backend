package com.paylink.biller.controller;

import com.paylink.biller.dto.request.CreateBillerRequest;
import com.paylink.biller.dto.request.CreateServiceRequest;
import com.paylink.biller.dto.request.UpdateBillerRequest;
import com.paylink.biller.dto.response.BillerDetailResponse;
import com.paylink.biller.dto.response.CategorizedBillersResponse;
import com.paylink.biller.dto.response.ServiceResponse;
import com.paylink.biller.service.CatalogService;
import io.swagger.v3.oas.annotations.Operation;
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
public class CatalogController {

    private final CatalogService catalogService;

    // =========================================================================
    // Customer Endpoints (FR-7)
    // =========================================================================

    @GetMapping("/api/v1/billers")
    @Operation(summary = "List active billers grouped and optionally filtered by category")
    public ResponseEntity<CategorizedBillersResponse> listActiveBillers(
            @RequestParam(required = false) String category) {
        return ResponseEntity.ok(catalogService.listActiveBillers(category));
    }

    @GetMapping("/api/v1/billers/{id}")
    @Operation(summary = "Get active biller details with active services and ordered input fields")
    public ResponseEntity<BillerDetailResponse> getActiveBiller(@PathVariable Long id) {
        return ResponseEntity.ok(catalogService.getActiveBillerDetails(id));
    }

    // =========================================================================
    // Admin Endpoints (FR-6, FR-25)
    // =========================================================================

    @PostMapping("/api/v1/admin/billers")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Create a new biller")
    public ResponseEntity<BillerDetailResponse> createBiller(
            @Valid @RequestBody CreateBillerRequest request) {
        BillerDetailResponse created = catalogService.createBiller(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/api/v1/admin/billers/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Update an existing biller")
    public ResponseEntity<BillerDetailResponse> updateBiller(
            @PathVariable Long id,
            @Valid @RequestBody UpdateBillerRequest request) {
        return ResponseEntity.ok(catalogService.updateBiller(id, request));
    }

    @PatchMapping("/api/v1/admin/billers/{id}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Disable a biller and its active services")
    public ResponseEntity<BillerDetailResponse> disableBiller(
            @PathVariable Long id,
            @RequestParam(required = false) String reason) {
        return ResponseEntity.ok(catalogService.disableBiller(id, reason));
    }

    @PostMapping("/api/v1/admin/billers/{billerId}/services")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Add a service with input field definitions to an active biller")
    public ResponseEntity<ServiceResponse> addService(
            @PathVariable Long billerId,
            @Valid @RequestBody CreateServiceRequest request) {
        ServiceResponse created = catalogService.addService(billerId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PatchMapping("/api/v1/admin/services/{serviceId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Disable an active service")
    public ResponseEntity<ServiceResponse> disableService(
            @PathVariable Long serviceId,
            @RequestParam(required = false) String reason) {
        return ResponseEntity.ok(catalogService.disableService(serviceId, reason));
    }
}