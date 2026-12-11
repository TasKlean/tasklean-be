package com.tasklean.api.domain.notification;

import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.notification.dto.NotificationResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * The caller's own notifications — read queries, unread counts, and marking one read. Every method
 * takes the caller's user id and scopes its query by it, so a notification is only ever reachable
 * by the person it belongs to.
 */
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationRepository notificationRepository;
    private final Clock clock;

    /**
     * Returns the caller's notifications, newest first.
     *
     * @param userId the caller's user id
     * @return the caller's notifications
     */
    public List<NotificationResponse> getMyNotifications(Long userId) {
        return notificationRepository.findByUserIdUserOrderByDateCreatedDesc(userId).stream()
                .map(NotificationResponse::from)
                .toList();
    }

    /**
     * Returns the caller's unread notifications, newest first.
     *
     * @param userId the caller's user id
     * @return the caller's unread notifications
     */
    public List<NotificationResponse> getMyUnreadNotifications(Long userId) {
        return notificationRepository.findByUserIdUserAndIsReadFalseOrderByDateCreatedDesc(userId).stream()
                .map(NotificationResponse::from)
                .toList();
    }

    /**
     * Returns the count of the caller's unread notifications.
     *
     * @param userId the caller's user id
     * @return the unread count
     */
    public long getMyUnreadCount(Long userId) {
        return notificationRepository.countByUserIdUserAndIsReadFalse(userId);
    }

    /**
     * Marks one of the caller's notifications as read and stamps the read time.
     *
     * <p>Ownership is part of the lookup rather than a separate check, so another person's
     * notification is indistinguishable from one that does not exist — a 403 here would confirm
     * which ids are real.
     *
     * @param userId the caller's user id
     * @param id     the notification id
     * @return the updated notification
     * @throws ResourceNotFoundException if the caller has no notification with that id
     */
    @Transactional
    public NotificationResponse markAsRead(Long userId, Long id) {
        Notification notification = notificationRepository
                .findByIdNotificationAndUserIdUser(id, userId)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.NOTIFICATION_NOT_FOUND));
        notification.setIsRead(true);
        notification.setReadAt(LocalDateTime.now(clock));
        return NotificationResponse.from(notificationRepository.save(notification));
    }
}
