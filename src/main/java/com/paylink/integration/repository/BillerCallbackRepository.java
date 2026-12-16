package com.paylink.integration.repository;

import com.paylink.integration.model.BillerCallback;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface BillerCallbackRepository extends JpaRepository<BillerCallback, Long> {
    Optional<BillerCallback> findByBillerIdAndExternalEventId(Long billerId, String externalEventId);
}
