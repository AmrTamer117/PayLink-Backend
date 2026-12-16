package com.paylink.fee.repository;

import com.paylink.biller.model.BillerStatus;
import com.paylink.fee.model.FeeRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface FeeRuleRepository extends JpaRepository<FeeRule, Long> {

    Optional<FeeRule> findFirstByServiceIdAndStatusOrderByEffectiveFromDesc(Long serviceId, BillerStatus status);
}
