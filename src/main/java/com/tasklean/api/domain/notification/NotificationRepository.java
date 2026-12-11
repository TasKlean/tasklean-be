package com.tasklean.api.domain.notification;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/** Data access for user notifications, including unread queries and counts. */
@Repository
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    List<Notification> findByUserIdUserOrderByDateCreatedDesc(Long userId);

    List<Notification> findByUserIdUserAndIsReadFalseOrderByDateCreatedDesc(Long userId);

    long countByUserIdUserAndIsReadFalse(Long userId);

    /** Ownership is in the query, so another person's notification simply does not resolve. */
    Optional<Notification> findByIdNotificationAndUserIdUser(Long idNotification, Long userId);
}
