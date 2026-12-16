package com.paylink.payment.repository;

import com.paylink.payment.model.BillInquiry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BillInquiryRepository extends JpaRepository<BillInquiry, Long> {

    List<BillInquiry> findByCustomerIdOrderByCreatedAtDesc(Long customerId);
}
