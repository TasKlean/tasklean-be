package com.tasklean.api.domain.notification;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/** Data access for user notifications, including unread queries and counts. */
@Repository
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    // Every finder feeding a response declares the same three paths: the response names the
    // actor, the task and the group by uid, which a proxy cannot serve.
    @EntityGraph(attributePaths = {"createdBy", "task", "group"})
    List<Notification> findByUserIdUserOrderByDateCreatedDesc(Long userId);

    @EntityGraph(attributePaths = {"createdBy", "task", "group"})
    List<Notification> findByUserIdUserAndIsReadFalseOrderByDateCreatedDesc(Long userId);

    long countByUserIdUserAndIsReadFalse(Long userId);

    /** Ownership is in the query, so another person's notification simply does not resolve. */
    @EntityGraph(attributePaths = {"createdBy", "task", "group"})
    Optional<Notification> findByUidAndUserIdUser(String uid, Long userId);
}
