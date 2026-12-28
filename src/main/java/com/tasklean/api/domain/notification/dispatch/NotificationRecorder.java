package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.notification.Notification;
import com.tasklean.api.domain.notification.NotificationRepository;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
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
     * Records one notification per recipient of a group event.
     *
     * <p>Takes memberships rather than accounts because the row keeps whether its recipient is the
     * person the event is about, and only a membership can be compared with the context's target.
     *
     * @param recipients the memberships the event reached
     * @param event      the event that happened
     * @param context    the occurrence, stored as the snapshot each record keeps
     * @return the stored notifications
     */
    public List<Notification> recordGroupEvent(List<GroupMember> recipients,
                                               NotificationEvent event,
                                               NotificationContext context) {
        List<Notification> records = recipients.stream()
                .map(recipient -> newRecord(recipient.getUser(), event, context,
                        isAbout(recipient, context)))
                .toList();
        return save(records, event);
    }

    /**
     * Records the in-app notification for an account notice.
     *
     * <p>Never about a membership: an account notice has no group, so nothing could name one.
     *
     * @param subject the account the notice is for
     * @param event   the notice that was raised
     * @param context the occurrence, empty for all but the device notice
     * @return the stored notification
     */
    public Notification recordAccountNotice(User subject, NotificationEvent event,
                                            NotificationContext context) {
        return save(List.of(newRecord(subject, event, context, false)), event).getFirst();
    }

    // The subject is named by a membership uid, so a recipient holding that uid is the one the
    // event is about. An event with no target leaves it null, which matches nobody.
    private boolean isAbout(GroupMember recipient, NotificationContext context) {
        return context.targetMemberUid() != null
                && Objects.equals(context.targetMemberUid(), recipient.getUid());
    }

    private Notification newRecord(User recipient, NotificationEvent event,
                                   NotificationContext context, boolean aboutRecipient) {
        return Notification.builder()
                .uid(UUID.randomUUID().toString())
                .event(event.name())
                .context(context)
                .user(recipient)
                .aboutRecipient(aboutRecipient)
                .build();
    }

    private List<Notification> save(List<Notification> records, NotificationEvent event) {
        List<Notification> saved = notificationRepository.saveAll(records);
        log.info("Recorded {} notification(s): event={}", saved.size(), event.name());
        return saved;
    }
}
