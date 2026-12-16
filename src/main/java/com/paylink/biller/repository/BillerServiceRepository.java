package com.paylink.biller.repository;

import com.paylink.biller.model.BillerService;
import com.paylink.biller.model.BillerStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BillerServiceRepository extends JpaRepository<BillerService, Long> {
    List<BillerService> findByBillerIdAndStatusOrderByNameAsc(Long billerId, BillerStatus status);
    Optional<BillerService> findByIdAndBillerId(Long id, Long billerId);
}
