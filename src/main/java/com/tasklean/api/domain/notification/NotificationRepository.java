package com.tasklean.api.domain.notification;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Data access for in-app notifications. Every finder is scoped by the owner, and none reads an
 * association: a notification carries its occurrence as a snapshot, so there is nothing to fetch.
 */
@Repository
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    /**
     * The newest page of somebody's notifications.
     *
     * @param userId the owner
     * @param limit  how many rows to read
     * @return the notifications, newest first
     */
    @Query("""
            select n from Notification n
            where n.user.idUser = :userId
            order by n.dateCreated desc, n.uid desc
            """)
    List<Notification> findPage(Long userId, Limit limit);

    /**
     * The page after a cursor's position.
     *
     * @param userId    the owner
     * @param createdAt the moment to resume after
     * @param uid       the uid to break a tie on that moment
     * @param limit     how many rows to read
     * @return the notifications after that position, newest first
     */
    // A tuple, not an or-form: Postgres pushes a row constructor into the index condition, where
    // the or-form is only a filter. Legal because both columns are NOT NULL - see the bible.
    @Query("""
            select n from Notification n
            where n.user.idUser = :userId
              and (n.dateCreated, n.uid) < (:createdAt, :uid)
            order by n.dateCreated desc, n.uid desc
            """)
    List<Notification> findPageAfter(Long userId, LocalDateTime createdAt, String uid, Limit limit);

    /**
     * The newest page of somebody's unread notifications.
     *
     * @param userId the owner
     * @param limit  how many rows to read
     * @return the unread notifications, newest first
     */
    @Query("""
            select n from Notification n
            where n.user.idUser = :userId and n.isRead = false
            order by n.dateCreated desc, n.uid desc
            """)
    List<Notification> findUnreadPage(Long userId, Limit limit);

    /**
     * The unread page after a cursor's position.
     *
     * @param userId    the owner
     * @param createdAt the moment to resume after
     * @param uid       the uid to break a tie on that moment
     * @param limit     how many rows to read
     * @return the unread notifications after that position, newest first
     */
    @Query("""
            select n from Notification n
            where n.user.idUser = :userId and n.isRead = false
              and (n.dateCreated, n.uid) < (:createdAt, :uid)
            order by n.dateCreated desc, n.uid desc
            """)
    List<Notification> findUnreadPageAfter(Long userId, LocalDateTime createdAt, String uid,
                                           Limit limit);

    long countByUserIdUserAndIsReadFalse(Long userId);

    /**
     * When the owner's newest notification was raised.
     *
     * @param userId the owner
     * @return the newest moment, or empty if they have none
     */
    @Query("select max(n.dateCreated) from Notification n where n.user.idUser = :userId")
    Optional<LocalDateTime> findNewestMoment(Long userId);

    /** Ownership is in the query, so another person's notification simply does not resolve. */
    Optional<Notification> findByUidAndUserIdUser(String uid, Long userId);

    /**
     * Marks every unread notification of one owner as read.
     *
     * @param userId the owner
     * @param readAt when they were read
     * @return how many rows were marked
     */
    @Modifying
    @Query("""
            update Notification n set n.isRead = true, n.readAt = :readAt
            where n.user.idUser = :userId and n.isRead = false
            """)
    int markAllRead(Long userId, LocalDateTime readAt);

    /**
     * The oldest notifications past the retention window, as a work list for the purge.
     *
     * @param before the cutoff; anything raised before it has expired
     * @param limit  how many to take in one batch
     * @return the expired notifications' ids
     */
    @Query("""
            select n.idNotification from Notification n
            where n.dateCreated < :before
            order by n.idNotification
            """)
    List<Long> findExpiredIds(LocalDateTime before, Limit limit);

    /**
     * Removes expired notifications. The one hard delete outside {@code task_tag} - soft-deleting
     * would move rows between buckets and reclaim nothing, which is what retention is for.
     *
     * @param ids the notifications to remove
     * @return how many rows were removed
     */
    @Modifying
    @Query("delete from Notification n where n.idNotification in :ids")
    int deleteByIds(List<Long> ids);
}
