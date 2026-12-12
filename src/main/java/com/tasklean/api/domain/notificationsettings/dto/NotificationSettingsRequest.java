package com.tasklean.api.domain.notificationsettings.dto;

import com.tasklean.api.common.validation.FieldLimits;
import com.tasklean.api.domain.notificationsettings.ChannelOverride;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalTime;
import java.util.List;

/**
 * The caller's whole notification configuration. A PUT carries the complete state, as everywhere
 * else in this API: an override the request leaves out is removed, so there is no second meaning
 * for a null and no separate endpoint to clear one.
 *
 * <p>Cadence is absent on purpose — only {@code IMMEDIATE} exists, so there is nothing to choose
 * yet. The response publishes it so the shape is already there when a digest arrives.
 */
@Getter
@Setter
public class NotificationSettingsRequest {

    /** Channel-wide overrides; null leaves the caller with none. */
    @Valid
    private ChannelOverride channels;

    /** Per-subject overrides; absent entries are removed. */
    @Size(max = FieldLimits.NOTIFICATION_SETTINGS_BATCH, message = "Too many entity overrides")
    private List<@Valid EntityOverride> entities;

    /** Per-event overrides; absent entries are removed. */
    @Size(max = FieldLimits.NOTIFICATION_SETTINGS_BATCH, message = "Too many event overrides")
    private List<@Valid EventOverride> events;

    // Both or neither, checked in the service: half a window would silence either nothing or
    // everything depending on how the comparison was written.
    @DateTimeFormat(iso = DateTimeFormat.ISO.TIME)
    private LocalTime quietHoursStart;

    @DateTimeFormat(iso = DateTimeFormat.ISO.TIME)
    private LocalTime quietHoursEnd;
}
