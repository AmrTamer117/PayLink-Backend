package com.paylink.integration.repository;

import com.paylink.integration.model.BillerCallback;
import com.paylink.integration.model.CallbackProcessingStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BillerCallbackRepository extends JpaRepository<BillerCallback, Long> {

    boolean existsByBillerIdAndExternalEventIdAndProcessingStatus(
            Long billerId,
            String externalEventId,
            CallbackProcessingStatus processingStatus
    );

    boolean existsByBillerIdAndCallbackReferenceAndPayloadHashAndProcessingStatus(
            Long billerId,
            String callbackReference,
            String payloadHash,
            CallbackProcessingStatus processingStatus
    );

    boolean existsByBillerIdAndCallbackReferenceAndProcessingStatus(
            Long billerId,
            String callbackReference,
            CallbackProcessingStatus processingStatus
    );

    List<BillerCallback> findByCallbackReferenceOrderByReceivedAtAsc(String callbackReference);
}
