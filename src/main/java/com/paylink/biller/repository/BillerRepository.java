package com.paylink.biller.repository;

import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface BillerRepository extends JpaRepository<Biller, Long> {

    boolean existsByCodeIgnoreCase(String code);

    boolean existsByNameIgnoreCase(String name);

    boolean existsByCodeIgnoreCaseAndIdNot(String code, Long id);

    boolean existsByNameIgnoreCaseAndIdNot(String name, Long id);

    List<Biller> findAllByStatusOrderByCategoryAscNameAsc(BillerStatus status);

    List<Biller> findAllByStatusAndCategoryIgnoreCaseOrderByNameAsc(BillerStatus status, String category);

    Optional<Biller> findByIdAndStatus(Long id, BillerStatus status);

    Optional<Biller> findByCodeIgnoreCase(String code);
}