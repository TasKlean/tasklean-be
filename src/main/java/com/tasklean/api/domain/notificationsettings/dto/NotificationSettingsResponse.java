package com.tasklean.api.domain.notificationsettings.dto;

import com.tasklean.api.domain.notificationsettings.ChannelOverride;
import com.tasklean.api.domain.notificationsettings.NotificationCadence;

import java.time.LocalTime;
import java.util.List;

/**
 * The caller's notification screen in one read: what they have overridden at each level, and what
 * every configurable event resolves to. Listing every event rather than only the changed ones
 * means a client never has to know the catalog's defaults itself.
 *
 * @param quietHoursStart when to stop delivering, or null if there are no quiet hours
 * @param quietHoursEnd   when to resume
 * @param emailCadence    how often email delivers; read-only while only one value exists
 * @param pushCadence     how often push delivers; read-only while only one value exists
 * @param channels        the channel-wide overrides, each null where none is saved
 * @param entities        one entry per configurable subject, each flag null where none is saved
 * @param events          one entry per configurable event, resolved
 */
public record NotificationSettingsResponse(
        LocalTime quietHoursStart,
        LocalTime quietHoursEnd,
        NotificationCadence emailCadence,
        NotificationCadence pushCadence,
        ChannelOverride channels,
        List<EntityOverride> entities,
        List<EventSetting> events) {
}
