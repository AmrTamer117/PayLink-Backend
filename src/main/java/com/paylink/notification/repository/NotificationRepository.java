package com.paylink.notification.repository;

import com.paylink.notification.model.DeliveryStatus;
import com.paylink.notification.model.Notification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    List<Notification> findByUserIdOrderByCreatedAtDesc(Long userId);

    Page<Notification> findByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable);

    List<Notification> findByStatusAndNextRetryAtLessThanEqualOrderByNextRetryAtAsc(
            DeliveryStatus status,
            Instant now
    );
}
