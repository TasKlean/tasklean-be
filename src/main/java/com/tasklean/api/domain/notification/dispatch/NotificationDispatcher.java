package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.NotificationSettingsLink;
import com.tasklean.api.domain.notification.catalog.ContextField;
import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import com.tasklean.api.domain.group.GroupRepository;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.notificationsettings.GroupMemberSettingsRepository;
import com.tasklean.api.domain.pushsubscription.PushSubscription;
import com.tasklean.api.domain.pushsubscription.PushSubscriptionRepository;
import com.tasklean.api.domain.notificationsettings.NotificationSettingsResolver;
import com.tasklean.api.domain.notification.dispatch.message.AccountEmailMessage;
import com.tasklean.api.domain.notification.dispatch.message.AccountNotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.ChannelMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationRecipient;
import com.tasklean.api.domain.notification.dispatch.message.PushMessage;
import com.tasklean.api.domain.notification.dispatch.message.RaisedNotification;
import com.tasklean.api.domain.notification.dispatch.message.WebPushSubscription;
import com.tasklean.api.domain.notificationsettings.QuietHours;
import com.tasklean.api.domain.user.User;
import com.tasklean.api.domain.user.UserRepository;
import com.tasklean.api.domain.usersettings.UserSettings;
import com.tasklean.api.domain.usersettings.UserSettingsRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
    private final UserRepository userRepository;
    private final UserSettingsRepository userSettingsRepository;
    private final GroupMemberSettingsRepository groupMemberSettingsRepository;
    private final RecipientResolver recipientResolver;
    private final NotificationSettingsResolver settingsResolver;
    private final NotificationRecorder notificationRecorder;
    private final ChannelHandoff channelHandoff;
    private final PushSubscriptionRepository pushSubscriptionRepository;
    private final NotificationSettingsLink settingsLink;
    private final QuietHours quietHours;
    private final ReaderClock readerClock;
    private final GroupClock groupClock;
    private final Clock clock;

    /**
     * Dispatches one raised event. Must run inside a transaction: it writes the in-app records and
     * reads associations off the roster it loaded.
     *
     * @param message the event and its occurrence, in either of its two shapes
     */
    public void dispatch(RaisedNotification message) {
        if (!declaredContextIsPresent(message.event(), message.context())) {
            return;
        }
        // Exhaustive over the sealed type, so a third shape cannot be added without being handled.
        switch (message) {
            case NotificationMessage group -> dispatchGroupEvent(group);
            case AccountNotificationMessage account -> dispatchAccountNotice(account);
        }
    }

    private void dispatchGroupEvent(NotificationMessage message) {
        NotificationEvent event = message.event();
        NotificationContext context = message.context();

        // The two shapes are not interchangeable: an account notice raised as a group event would
        // look for a group that does not exist, and a group event raised as an account notice would
        // reach one person instead of a household.
        if (!event.isConfigurable()) {
            log.error("Notification dropped, an account notice was raised as a group event: "
                    + "event={}", event.name());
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
        List<GroupMember> recipients = recipientResolver.resolve(
                event, context, withDepartedSubject(event, context, group.get(), roster));
        if (recipients.isEmpty()) {
            log.debug("Notification reached nobody: event={} group={}",
                    event.name(), context.groupUid());
            return;
        }

        // In-app is not a channel, so the record is written before any channel is consulted.
        notificationRecorder.recordGroupEvent(recipients, event, context);

        Map<Long, UserSettings> accountSettings = accountSettingsOf(recipients);
        Map<Long, Set<String>> groupSilences = groupSilencesOf(recipients);
        Map<Long, List<PushSubscription>> pushAddresses = pushAddressesOf(recipients);
        // The same for every recipient of one group event, so resolved once rather than per device.
        String settingsUrl = settingsLink.forEvent(event.name(), context.groupUid());

        for (GroupMember recipient : recipients) {
            Long userId = recipient.getUser().getIdUser();
            UserSettings settings = accountSettings.get(userId);
            // Resolved once and used three times over: to know whether they are asleep, to say
            // what clock the message is in, and to read its moments on that clock.
            ZoneId zone = zoneFor(settings, group.get());
            // One window per account covering both channels, so it is asked once per recipient
            // rather than inside the channel loop. The in-app record is already written above:
            // quiet hours keep a notification quiet, they never lose it.
            if (quietHours.areOpen(settings, zone)) {
                log.debug("Notification kept quiet: event={} member={}",
                        event.name(), recipient.getUid());
                continue;
            }
            ChannelMessage resolved = ChannelMessage.of(message,
                    resolve(recipient, settings, zone), readerClock.contextFor(context, zone));
            for (NotificationChannel channel : NotificationChannel.values()) {
                boolean enabled = settingsResolver.isEnabled(event, channel,
                        settings == null ? null : settings.getNotifications(),
                        groupSilences.get(recipient.getIdGroupMember()));
                if (!enabled) {
                    continue;
                }
                switch (channel) {
                    case EMAIL -> channelHandoff.handOff(channel, resolved);
                    // One message per address, not one per person: a recipient signed in on three
                    // devices hears about it on all three, and a failure against one of them parks
                    // without taking the other two with it.
                    case PUSH -> pushAddresses
                            .getOrDefault(userId, List.of())
                            .forEach(address -> channelHandoff.handOff(
                                    PushMessage.of(resolved, wireShapeOf(address), settingsUrl)));
                }
            }
        }
    }

    private void dispatchAccountNotice(AccountNotificationMessage message) {
        NotificationEvent event = message.event();

        if (event.isConfigurable()) {
            log.error("Notification dropped, a group event was raised as an account notice: "
                    + "event={}", event.name());
            return;
        }

        // Unfiltered, like the group lookup: "your account was deactivated" is a notice about the
        // account no longer being active, so the row it is about is never the active one.
        Optional<User> subject = userRepository.findByUid(message.userUid());
        if (subject.isEmpty()) {
            // Thrown rather than dropped, because the usual reason is a race and not a mistake: an
            // essential notice is published from inside the producer's transaction, so this can read
            // before that commit lands. Returning here acked the message, which lost a verification
            // code in silence while the request still answered 200. A retry two seconds later finds
            // the row; a subject that truly is not there parks, where it can be seen.
            throw new IllegalStateException(
                    "Account notice subject not found, retrying: event=" + event.name());
        }

        // Written for an account notice too: somebody who deleted the email still finds it here.
        notificationRecorder.recordAccountNotice(subject.get(), event, message.context());

        // One read for both halves of how a notice is written: the subject's language, and the
        // clock it states times in. No group here to fall back on, so somebody who has never
        // recorded a zone simply has none, and the notice keeps UTC - which is what an absent
        // timeZone on the wire means.
        UserSettings settings = userSettingsRepository
                .findByUserIdUser(subject.get().getIdUser()).orElse(null);
        ZoneId zone = settings == null || settings.getTimeZone() == null
                ? null : ZoneId.of(settings.getTimeZone());
        NotificationRecipient resolved = new NotificationRecipient(
                subject.get().getUid(), null, subject.get().getEmail(),
                settings == null ? UserSettings.DEFAULT_LOCALE : settings.getLocale(),
                zone == null ? null : zone.getId());
        // No settings are consulted for whether to send: a notice is not configurable, by N20.
        channelHandoff.handOff(AccountEmailMessage.of(message, resolved,
                readerClock.contextFor(message.context(), zone)));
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

    // The account's own zone is what a person reads times in; without one, the group they are
    // hearing about is the best guess available - a group event always has one, so never UTC.
    private ZoneId zoneFor(UserSettings settings, Group group) {
        return settings == null || settings.getTimeZone() == null
                ? groupClock.zoneOf(group)
                : ZoneId.of(settings.getTimeZone());
    }

    private NotificationRecipient resolve(GroupMember recipient, UserSettings settings, ZoneId zone) {
        User user = recipient.getUser();
        return new NotificationRecipient(user.getUid(), recipient.getUid(), user.getEmail(),
                settings == null ? UserSettings.DEFAULT_LOCALE : settings.getLocale(), zone.getId());
    }

    /**
     * The roster the recipient rules are drawn from, with the departed subject added for the one
     * event that declares it needs them.
     *
     * <p>Every rule narrows the group's <em>active</em> memberships, so an event about a membership
     * that has just ended cannot otherwise reach its own subject - the person being removed is the
     * only one on the roster at the moment it happens and off it by the time this runs. The
     * exception is deliberately per event rather than per rule: widening {@code SELF} itself would
     * let every event carrying it reach somebody who has left.
     *
     * @param event   the event being dispatched
     * @param context the occurrence, naming the target
     * @param group   the group the event belongs to
     * @param roster  the group's active memberships
     * @return the roster, plus the subject where the event reaches a departed one
     */
    private List<GroupMember> withDepartedSubject(NotificationEvent event,
                                                  NotificationContext context, Group group,
                                                  List<GroupMember> roster) {
        if (!event.isReachesDepartedSubject() || context.targetMemberUid() == null
                || roster.stream().anyMatch(m -> context.targetMemberUid().equals(m.getUid()))) {
            return roster;
        }

        Optional<GroupMember> departed =
                groupMemberRepository.findWithUserByUid(context.targetMemberUid());
        // The group has to match, or a uid from another household would be notified about this one.
        if (departed.isEmpty()
                || !group.getIdGroup().equals(departed.get().getGroup().getIdGroup())) {
            log.warn("Departed subject not found for its group: event={} member={}",
                    event.name(), context.targetMemberUid());
            return roster;
        }

        return Stream.concat(roster.stream(), departed.stream()).toList();
    }

    // One query for the whole fan-out rather than one per recipient, however many there are. The
    // row carries both the notification choices and the language, so it is read once for both.
    private Map<Long, UserSettings> accountSettingsOf(List<GroupMember> recipients) {
        List<Long> userIds = recipients.stream()
                .map(member -> member.getUser().getIdUser())
                .toList();
        return userSettingsRepository.findByUserIdUserIn(userIds).stream()
                .collect(Collectors.toMap(
                        settings -> settings.getUser().getIdUser(), Function.identity()));
    }

    /**
     * Every push address these recipients may actually be reached on, grouped by account.
     *
     * <p>One query for the whole roster rather than one per recipient: this runs on every
     * notification raised. The rule for what is deliverable lives in the finder - an active device
     * that still holds a live session - because "signed in" is not a column anybody could keep in
     * step: logout revokes a refresh token and touches neither the device nor the subscription.
     */
    private Map<Long, List<PushSubscription>> pushAddressesOf(List<GroupMember> recipients) {
        List<Long> userIds = recipients.stream()
                .map(member -> member.getUser().getIdUser())
                .toList();
        return pushSubscriptionRepository
                .findDeliverableForUsers(userIds, LocalDateTime.now(clock)).stream()
                .collect(Collectors.groupingBy(
                        address -> address.getDevice().getUser().getIdUser()));
    }

    private static WebPushSubscription wireShapeOf(PushSubscription address) {
        return new WebPushSubscription(address.getUid(), address.getEndpoint(),
                address.getP256dh(), address.getAuth());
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
