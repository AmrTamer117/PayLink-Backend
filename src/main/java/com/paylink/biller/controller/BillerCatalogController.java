package com.paylink.biller.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.biller.dto.CatalogRequests;
import com.paylink.biller.dto.CatalogResponses;
import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.service.CatalogService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/billers")
@RequiredArgsConstructor
public class BillerCatalogController {

    private final CatalogService catalogService;

    @GetMapping
    public List<CatalogResponses.BillerView> getActiveCatalog() {
        return catalogService.getActiveCatalog();
    }

    @GetMapping("/{billerId}")
    public CatalogResponses.BillerView getActiveBiller(@PathVariable Long billerId) {
        return catalogService.getActiveBiller(billerId);
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public CatalogResponses.BillerView createBiller(
            @AuthenticationPrincipal CustomUserDetails user,
            @Valid @RequestBody CatalogRequests.CreateBillerRequest request) {
        return catalogService.createBiller(user.getUserId(), request);
    }

    @PutMapping("/{billerId}")
    @PreAuthorize("hasRole('ADMIN')")
    public CatalogResponses.BillerView updateBiller(
            @AuthenticationPrincipal CustomUserDetails user,
            @PathVariable Long billerId,
            @Valid @RequestBody CatalogRequests.UpdateBillerRequest request) {
        return catalogService.updateBiller(user.getUserId(), billerId, request);
    }

    @PatchMapping("/{billerId}/status")
    @PreAuthorize("hasRole('ADMIN')")
    public CatalogResponses.BillerView setBillerStatus(
            @AuthenticationPrincipal CustomUserDetails user,
            @PathVariable Long billerId,
            @RequestParam BillerStatus status,
            @RequestParam String reason) {
        return catalogService.setBillerStatus(user.getUserId(), billerId, status, reason);
    }

    @PostMapping("/{billerId}/services")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public CatalogResponses.ServiceView addService(
            @AuthenticationPrincipal CustomUserDetails user,
            @PathVariable Long billerId,
            @Valid @RequestBody CatalogRequests.ServiceRequest request) {
        return catalogService.addService(user.getUserId(), billerId, request);
    }

    @PutMapping("/{billerId}/services/{serviceId}")
    @PreAuthorize("hasRole('ADMIN')")
    public CatalogResponses.ServiceView updateService(
            @AuthenticationPrincipal CustomUserDetails user,
            @PathVariable Long billerId,
            @PathVariable Long serviceId,
            @Valid @RequestBody CatalogRequests.ServiceRequest request) {
        return catalogService.updateService(user.getUserId(), billerId, serviceId, request);
    }

    @PatchMapping("/{billerId}/services/{serviceId}/status")
    @PreAuthorize("hasRole('ADMIN')")
    public CatalogResponses.ServiceView setServiceStatus(
            @AuthenticationPrincipal CustomUserDetails user,
            @PathVariable Long billerId,
            @PathVariable Long serviceId,
            @RequestParam BillerStatus status,
            @RequestParam String reason) {
        return catalogService.setServiceStatus(
                user.getUserId(), billerId, serviceId, status, reason);
    }

    @PostMapping("/{billerId}/services/{serviceId}/validate-inputs")
    public CatalogResponses.InputValidationResponse validateInputs(
            @PathVariable Long billerId,
            @PathVariable Long serviceId,
            @RequestBody CatalogRequests.InputValuesRequest request) {
        return catalogService.validateInputValues(
                billerId, serviceId, request == null ? null : request.values());
    }
}
