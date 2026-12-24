package com.tasklean.api.domain.notification;

import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.KeysetCursor;
import com.tasklean.api.common.validation.FieldLimits;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.notification.dto.NotificationPage;
import com.tasklean.api.domain.notification.dto.NotificationQueryRequest;
import com.tasklean.api.domain.notification.dto.NotificationResponse;
import com.tasklean.api.domain.notification.dto.NotificationSummaryResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * The caller's own notifications: the badge, the list, and marking them read. Every method takes
 * the caller's user id and scopes its query by it, so a notification is only ever reachable by the
 * person it belongs to.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationRepository notificationRepository;
    private final NotificationSettingsLink settingsLink;
    private final KeysetCursor keysetCursor;
    private final Clock clock;

    /**
     * The badge: unread count and when the newest arrived. The call a client polls, so it reads two
     * aggregates and no notifications.
     *
     * @param userId the caller's user id
     * @return the summary
     */
    public NotificationSummaryResponse getMySummary(Long userId) {
        return new NotificationSummaryResponse(
                notificationRepository.countByUserIdUserAndIsReadFalse(userId),
                notificationRepository.findNewestMoment(userId).orElse(null),
                settingsLink.forAccount());
    }

    /**
     * A page of the caller's notifications, newest first.
     *
     * @param userId the caller's user id
     * @param query  the cursor, the unread filter and the page size
     * @return the page, with a cursor when a further notification exists
     */
    public NotificationPage getMyNotifications(Long userId, NotificationQueryRequest query) {
        int limit = pageSize(query);
        boolean unreadOnly = Boolean.TRUE.equals(query.getUnreadOnly());
        KeysetCursor.Position after = keysetCursor.decode(query.getCursor());

        // One row more than the page holds, so a cursor is handed out only when a further
        // notification really exists rather than whenever a page came back full.
        List<Notification> items = new ArrayList<>(read(userId, unreadOnly, after, limit + 1));
        boolean hasMore = items.size() > limit;
        if (hasMore) {
            items.removeLast();
        }

        return NotificationPage.builder()
                .items(items.stream().map(this::respond).toList())
                .nextCursor(hasMore
                        ? keysetCursor.encode(items.getLast().getDateCreated(),
                                items.getLast().getUid())
                        : null)
                .unread(notificationRepository.countByUserIdUserAndIsReadFalse(userId))
                .build();
    }

    /**
     * Marks one of the caller's notifications as read and stamps the read time.
     *
     * <p>Ownership is part of the lookup rather than a separate check, so another person's
     * notification is indistinguishable from one that does not exist - a 403 here would confirm
     * which uids are real.
     *
     * @param userId the caller's user id
     * @param uid    the notification's uid
     * @return the updated notification
     * @throws ResourceNotFoundException if the caller has no notification with that uid
     */
    @Transactional
    public NotificationResponse markAsRead(Long userId, String uid) {
        Notification notification = notificationRepository
                .findByUidAndUserIdUser(uid, userId)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.NOTIFICATION_NOT_FOUND));
        notification.setIsRead(true);
        notification.setReadAt(LocalDateTime.now(clock));
        return respond(notificationRepository.save(notification));
    }

    /**
     * Marks every unread notification of the caller's as read, for the "clear the badge" action.
     *
     * @param userId the caller's user id
     * @return how many were marked
     */
    @Transactional
    public long markAllAsRead(Long userId) {
        // One statement rather than a read-then-save loop: a badge with a hundred unread behind it
        // is one update, and nothing about the rows is needed to mark them.
        int marked = notificationRepository.markAllRead(userId, LocalDateTime.now(clock));
        log.info("Notifications marked read: count={}", marked);
        return marked;
    }

    // A bound parameter sent with no value binds null rather than the field's default, and a
    // size of zero would hand out a cursor for a page that came back empty.
    private int pageSize(NotificationQueryRequest query) {
        return query.getLimit() == null ? FieldLimits.NOTIFICATION_PAGE_SIZE : query.getLimit();
    }

    private List<Notification> read(Long userId, boolean unreadOnly, KeysetCursor.Position after,
                                    int size) {
        Limit limit = Limit.of(size);
        if (after == null) {
            return unreadOnly
                    ? notificationRepository.findUnreadPage(userId, limit)
                    : notificationRepository.findPage(userId, limit);
        }
        // A finder per shape rather than a null guard in the query: Postgres cannot infer a bare
        // parameter's type inside an "is null" test and refuses the statement.
        return unreadOnly
                ? notificationRepository.findUnreadPageAfter(userId, after.timestamp(), after.uid(), limit)
                : notificationRepository.findPageAfter(userId, after.timestamp(), after.uid(), limit);
    }

    private NotificationResponse respond(Notification notification) {
        String groupUid = notification.getContext() == null
                ? null : notification.getContext().groupUid();
        return NotificationResponse.from(notification,
                settingsLink.forEvent(notification.getEvent(), groupUid));
    }
}
