package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.Notification;
import com.tasklean.api.domain.notification.NotificationRepository;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Writes the in-app record for everybody an event reached. In-app is not a channel, so this runs
 * whatever the recipients' settings say: a notification is never lost, only quiet.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationRecorder {

    private final NotificationRepository notificationRepository;

    /**
     * Records one notification per recipient.
     *
     * @param recipients the accounts the event reached
     * @param event      the event that happened
     * @param context    the occurrence, stored as the snapshot each record keeps
     * @return the stored notifications
     */
    public List<Notification> record(List<User> recipients, NotificationEvent event,
                                     NotificationContext context) {
        List<Notification> records = recipients.stream()
                .map(recipient -> Notification.builder()
                        .uid(UUID.randomUUID().toString())
                        .event(event.name())
                        .context(context)
                        .user(recipient)
                        .build())
                .toList();

        List<Notification> saved = notificationRepository.saveAll(records);
        log.info("Recorded {} notification(s): event={}", saved.size(), event.name());
        return saved;
    }
}
