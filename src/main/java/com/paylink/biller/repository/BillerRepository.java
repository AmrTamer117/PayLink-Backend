package com.paylink.biller.repository;

import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BillerRepository extends JpaRepository<Biller, Long> {
    List<Biller> findByStatusOrderByCategoryAscNameAsc(BillerStatus status);
    Optional<Biller> findByCodeIgnoreCase(String code);
    Optional<Biller> findByNameIgnoreCase(String name);
}
