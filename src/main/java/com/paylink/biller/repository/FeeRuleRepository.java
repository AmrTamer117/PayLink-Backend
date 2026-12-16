package com.paylink.biller.repository;

import com.paylink.biller.model.BillerStatus;
import com.paylink.fee.model.FeeRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FeeRuleRepository extends JpaRepository<FeeRule, Long> {
    List<FeeRule> findByServiceIdAndStatusOrderByEffectiveFromDesc(
            Long serviceId, BillerStatus status);
}
