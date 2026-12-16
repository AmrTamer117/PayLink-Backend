package com.paylink.biller.repository;

import com.paylink.biller.model.BillerService;
import com.paylink.biller.model.BillerStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface BillerServiceRepository extends JpaRepository<BillerService, Long> {

    boolean existsByBillerIdAndNameIgnoreCase(Long billerId, String name);

    List<BillerService> findAllByBillerIdAndStatusOrderByIdAsc(Long billerId, BillerStatus status);

    Optional<BillerService> findByIdAndStatus(Long id, BillerStatus status);
}