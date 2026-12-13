package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notificationsettings.dto.EventSetting;
import com.tasklean.api.domain.notificationsettings.dto.GroupMemberSettingsRequest;
import com.tasklean.api.domain.notificationsettings.dto.GroupMemberSettingsResponse;
import com.tasklean.api.domain.usersettings.UserSettingsRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.stream.Collectors;
import java.util.List;
import java.util.Set;

/**
 * A member's own preferences for one group. Today that is which events they have silenced there;
 * the resource is deliberately the membership's settings rather than a notifications-only one,
 * because a mute will not be the only thing a member wants to keep per group.
 *
 * <p>A mute can only ever narrow what the account already allows: the document stores a list of
 * silences with no value that could switch something back on, so the rule is a property of the
 * shape rather than something this service has to enforce.
 */
@Service
public class GroupMemberSettingsService {

    private final GroupMemberRepository groupMemberRepository;
    private final GroupMemberSettingsRepository settingsRepository;
    private final UserSettingsRepository userSettingsRepository;
    private final NotificationSettingsResolver resolver;

    // A write runs through a template rather than @Transactional because losing the insert race
    // dooms the current transaction: the retry can only see the winner's row in a fresh one.
    private final TransactionTemplate transactionTemplate;

    public GroupMemberSettingsService(GroupMemberRepository groupMemberRepository,
                                      GroupMemberSettingsRepository settingsRepository,
                                      UserSettingsRepository userSettingsRepository,
                                      NotificationSettingsResolver resolver,
                                      PlatformTransactionManager transactionManager) {
        this.groupMemberRepository = groupMemberRepository;
        this.settingsRepository = settingsRepository;
        this.userSettingsRepository = userSettingsRepository;
        this.resolver = resolver;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * Reads the caller's preferences for one group, with every configurable event resolved
     * against both their account settings and this group's silences.
     *
     * @param memberUid the caller's own membership, already proved theirs by the endpoint
     * @return the silenced events and the resolved events
     * @throws ResourceNotFoundException if the membership is unknown or has ended
     */
    @Transactional(readOnly = true)
    public GroupMemberSettingsResponse getSettings(String memberUid) {
        GroupMember member = requireActiveMembership(memberUid);
        return response(member, stored(member));
    }

    /**
     * Replaces the caller's preferences for one group. The request carries the complete state,
     * so an event the list leaves out is unsilenced.
     *
     * @param memberUid the caller's own membership, already proved theirs by the endpoint
     * @param request   the complete set of events to silence
     * @return the preferences as they now resolve
     * @throws InvalidRequestException   if an account notice is named; those are never muteable
     * @throws ResourceNotFoundException if the membership is unknown or has ended
     */
    public GroupMemberSettingsResponse replaceSettings(String memberUid,
                                                       GroupMemberSettingsRequest request) {
        Set<NotificationEvent> wanted = validated(request);
        try {
            return transactionTemplate.execute(status -> applyReplace(memberUid, wanted));
        } catch (DataIntegrityViolationException e) {
            // A concurrent first write committed the row first. Retrying in a clean transaction
            // now finds that row and updates it instead of inserting a duplicate.
            return transactionTemplate.execute(status -> applyReplace(memberUid, wanted));
        }
    }

    private GroupMemberSettingsResponse applyReplace(String memberUid,
                                                     Set<NotificationEvent> wanted) {
        GroupMember member = requireActiveMembership(memberUid);
        GroupMemberSettings settings = settingsRepository
                .findByGroupMemberIdGroupMember(member.getIdGroupMember())
                .orElseGet(() -> GroupMemberSettings.builder().groupMember(member).build());

        settings.setNotifications(MemberNotificationSettings.of(
                wanted.stream().map(NotificationEvent::name).toList()));
        settingsRepository.save(settings);

        return response(member, wanted.stream().map(NotificationEvent::name)
                .collect(Collectors.toSet()));
    }

    // Validated before the transaction opens: nothing here needs stored state, and a refused
    // request should not have taken a write lock to find out.
    private Set<NotificationEvent> validated(GroupMemberSettingsRequest request) {
        if (request.getMutedEvents() == null) {
            return Set.of();
        }
        // A LinkedHashSet rather than the list: a caller repeating an event means it once.
        Set<NotificationEvent> wanted = new LinkedHashSet<>(request.getMutedEvents());
        for (NotificationEvent event : wanted) {
            if (!event.isConfigurable()) {
                throw new InvalidRequestException(
                        "Account notices cannot be muted: " + event,
                        ErrorCodes.NOTIFICATION_EVENT_NOT_CONFIGURABLE);
            }
        }
        return wanted;
    }

    private GroupMemberSettingsResponse response(GroupMember member, Set<String> muted) {
        NotificationOverrides overrides = userSettingsRepository
                .findByUserIdUser(member.getUser().getIdUser())
                .map(com.tasklean.api.domain.usersettings.UserSettings::getNotifications)
                .orElse(null);

        List<EventSetting> events = Arrays.stream(NotificationEvent.values())
                .filter(NotificationEvent::isConfigurable)
                .map(event -> new EventSetting(event, event.getEntity(),
                        resolver.isEnabled(event, NotificationChannel.EMAIL, overrides, muted),
                        resolver.isEnabled(event, NotificationChannel.PUSH, overrides, muted)))
                .toList();

        // Reported in catalog order rather than as stored, and a name the catalog no longer has is
        // simply left out: the document keeps names so the catalog can change without a migration.
        List<NotificationEvent> mutedEvents = Arrays.stream(NotificationEvent.values())
                .filter(event -> muted.contains(event.name()))
                .toList();

        return new GroupMemberSettingsResponse(mutedEvents, events);
    }

    private Set<String> stored(GroupMember member) {
        return settingsRepository.findByGroupMemberIdGroupMember(member.getIdGroupMember())
                .map(GroupMemberSettings::getNotifications)
                .map(MemberNotificationSettings::mutedEvents)
                .orElseGet(Set::of);
    }

    private GroupMember requireActiveMembership(String memberUid) {
        return groupMemberRepository.findByUidAndIsActiveTrue(memberUid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.GROUP_MEMBER_NOT_FOUND));
    }
}
