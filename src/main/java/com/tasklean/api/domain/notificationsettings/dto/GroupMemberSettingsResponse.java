package com.tasklean.api.domain.notificationsettings.dto;

import com.tasklean.api.domain.notification.catalog.NotificationEvent;

import java.util.List;

/**
 * A member's preferences for one group, and what they actually resolve to there. The resolved
 * list already has the account settings and this group's mutes applied, so the screen can
 * show what will really arrive rather than making the client combine two reads itself.
 *
 * @param mutedEvents what this member has silenced in this group
 * @param events      one entry per configurable event, resolved for this group
 */
public record GroupMemberSettingsResponse(
        List<NotificationEvent> mutedEvents,
        List<EventSetting> events) {
}
