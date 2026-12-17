package com.paylink.biller.service;

import com.paylink.biller.dto.request.CreateBillerRequest;
import com.paylink.biller.dto.request.CreateServiceRequest;
import com.paylink.biller.dto.request.UpdateBillerRequest;
import com.paylink.biller.dto.response.BillerDetailResponse;
import com.paylink.biller.dto.response.CategorizedBillersResponse;
import com.paylink.biller.dto.response.ServiceResponse;
import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;

import java.util.Map;
import java.util.Optional;

public interface CatalogService {

    // Customer read operations
    CategorizedBillersResponse listActiveBillers(String category);

    BillerDetailResponse getActiveBillerDetails(Long billerId);

    // Admin write operations (audited via FR-25)
    BillerDetailResponse createBiller(CreateBillerRequest request);

    BillerDetailResponse updateBiller(Long billerId, UpdateBillerRequest request);

    BillerDetailResponse disableBiller(Long billerId, String reason);

    ServiceResponse addService(Long billerId, CreateServiceRequest request);

    ServiceResponse disableService(Long serviceId, String reason);

    // Internal read & validation methods for Payment & Integration modules
    Biller getActiveBiller(Long billerId);

    BillerService getActiveService(Long serviceId);

    Optional<Biller> findBillerById(Long billerId);

    Optional<BillerService> findServiceById(Long serviceId);

    void validateInputValues(BillerService service, Map<String, Object> inputValues);
}