package com.tasklean.api.domain.notification.dto;

import com.tasklean.api.domain.notification.Notification;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import lombok.Builder;

import java.time.LocalDateTime;

/**
 * One notification as the client reads it: which event it was, the occurrence behind it, and
 * whether it has been read.
 *
 * <p>No rendered title or message. The client builds the sentence from the context, which is what
 * makes it translatable. It also names nobody: every notification endpoint is self-scoped, so the
 * recipient could only ever be the caller.
 *
 * @param uid         how the client addresses this notification
 * @param event       the catalog event's name, which the client maps to its own copy
 * @param context     the occurrence, as it read when the notification was raised
 * @param isRead      whether it has been read
 * @param readAt      when it was read, or null
 * @param dateCreated when it was raised
 * @param settingsUrl where the recipient goes to stop receiving this kind of notification
 */
@Builder
public record NotificationResponse(
        String uid,
        String event,
        NotificationContext context,
        Boolean isRead,
        LocalDateTime readAt,
        LocalDateTime dateCreated,
        String settingsUrl) {

    /**
     * Maps a stored notification to its response.
     *
     * @param notification the stored notification
     * @param settingsUrl  the settings link for its group, built by {@code NotificationSettingsLink}
     * @return the response
     */
    public static NotificationResponse from(Notification notification, String settingsUrl) {
        return NotificationResponse.builder()
                .uid(notification.getUid())
                .event(notification.getEvent())
                .context(notification.getContext())
                .isRead(notification.getIsRead())
                .readAt(notification.getReadAt())
                .dateCreated(notification.getDateCreated())
                .settingsUrl(settingsUrl)
                .build();
    }
}
