package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.ContextField;
import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupRepository;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.notificationsettings.GroupMemberSettingsRepository;
import com.tasklean.api.domain.notificationsettings.NotificationSettingsResolver;
import com.tasklean.api.domain.notificationsettings.NotificationOverrides;
import com.tasklean.api.domain.usersettings.UserSettings;
import com.tasklean.api.domain.usersettings.UserSettingsRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Turns one raised event into who hears about it and on which channels: reads the catalog, resolves
 * the recipients, writes each one's in-app record, then hands the enabled channels off.
 *
 * <p>All of the fan-out lives here rather than in the services that raise events, so "who cares
 * about this" is decided in one place and a producer only has to say what happened.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationDispatcher {

    private final GroupRepository groupRepository;
    private final GroupMemberRepository groupMemberRepository;
    private final UserSettingsRepository userSettingsRepository;
    private final GroupMemberSettingsRepository groupMemberSettingsRepository;
    private final RecipientResolver recipientResolver;
    private final NotificationSettingsResolver settingsResolver;
    private final NotificationRecorder notificationRecorder;
    private final ChannelHandoff channelHandoff;

    /**
     * Dispatches one raised event. Must run inside a transaction: it writes the in-app records and
     * reads associations off the roster it loaded.
     *
     * @param message the event and its occurrence
     */
    public void dispatch(NotificationMessage message) {
        NotificationEvent event = message.event();
        NotificationContext context = message.context();

        if (!declaredContextIsPresent(event, context)) {
            return;
        }

        // Unfiltered on purpose: an event about a group being deleted is raised against a group
        // that is on its way out, and it still has to reach the people who were in it.
        Optional<Group> group = groupRepository.findByUid(context.groupUid());
        if (group.isEmpty()) {
            log.warn("Notification dropped, group not found: event={} group={}",
                    event.name(), context.groupUid());
            return;
        }

        List<GroupMember> roster =
                groupMemberRepository.findByGroupIdGroupAndIsActiveTrue(group.get().getIdGroup());
        List<GroupMember> recipients = recipientResolver.resolve(event, context, roster);
        if (recipients.isEmpty()) {
            log.debug("Notification reached nobody: event={} group={}",
                    event.name(), context.groupUid());
            return;
        }

        // In-app is not a channel, so the record is written before any channel is consulted.
        notificationRecorder.record(
                recipients.stream().map(GroupMember::getUser).toList(), event, context);

        Map<Long, NotificationOverrides> accountChoices = accountChoicesOf(recipients);
        Map<Long, Set<String>> groupSilences = groupSilencesOf(recipients);

        for (GroupMember recipient : recipients) {
            for (NotificationChannel channel : NotificationChannel.values()) {
                boolean enabled = settingsResolver.isEnabled(event, channel,
                        accountChoices.get(recipient.getUser().getIdUser()),
                        groupSilences.get(recipient.getIdGroupMember()));
                if (enabled) {
                    channelHandoff.handOff(channel, recipient, message);
                }
            }
        }
    }

    // A producer that left out a field its event declares would reach nobody, or reach the wrong
    // people, with nothing to show it had happened. Cheaper to refuse the message and say so.
    private boolean declaredContextIsPresent(NotificationEvent event, NotificationContext context) {
        Set<ContextField> missing = event.getContext().stream()
                .filter(field -> !context.filledFields().contains(field))
                .collect(Collectors.toUnmodifiableSet());
        if (missing.isEmpty()) {
            return true;
        }
        log.error("Notification dropped, context incomplete: event={} missing={}",
                event.name(), missing);
        return false;
    }

    // One query for the whole fan-out rather than one per recipient, however many there are.
    private Map<Long, NotificationOverrides> accountChoicesOf(List<GroupMember> recipients) {
        List<Long> userIds = recipients.stream()
                .map(member -> member.getUser().getIdUser())
                .toList();
        return userSettingsRepository.findByUserIdUserIn(userIds).stream()
                .filter(settings -> settings.getNotifications() != null)
                .collect(Collectors.toMap(
                        settings -> settings.getUser().getIdUser(), UserSettings::getNotifications));
    }

    private Map<Long, Set<String>> groupSilencesOf(List<GroupMember> recipients) {
        List<Long> memberIds = recipients.stream().map(GroupMember::getIdGroupMember).toList();
        return groupMemberSettingsRepository.findByGroupMemberIdGroupMemberIn(memberIds).stream()
                .filter(settings -> settings.getNotifications() != null)
                .collect(Collectors.toMap(
                        settings -> settings.getGroupMember().getIdGroupMember(),
                        settings -> settings.getNotifications().mutedEvents()));
    }
}
