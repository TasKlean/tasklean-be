package com.tasklean.api.domain.notificationsettings.dto;

import com.tasklean.api.common.validation.FieldLimits;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * A member's own preferences for one group. Notification mutes are the first of them and will
 * not be the last, which is why the resource is the membership's settings rather than a
 * notifications-only path.
 *
 * <p>A PUT carries the complete state: an event the list leaves out is unmuted.
 */
@Getter
@Setter
public class GroupMemberSettingsRequest {

    /** The events to silence in this group; absent entries are unmuted. */
    @Size(max = FieldLimits.NOTIFICATION_SETTINGS_BATCH, message = "Too many muted events")
    private List<@NotNull(message = "Event is required") NotificationEvent> mutedEvents;
}
