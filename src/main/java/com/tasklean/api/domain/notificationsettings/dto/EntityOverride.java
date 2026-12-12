package com.tasklean.api.domain.notificationsettings.dto;

import com.tasklean.api.domain.notification.NotificationEntityType;
import com.tasklean.api.domain.notificationsettings.ChannelOverride;
import jakarta.validation.constraints.NotNull;

/**
 * An override covering everything about one subject. Shared by the read and the write, like
 * {@link ChannelOverride}.
 *
 * @param entity which subject
 * @param email  {@code null} if no entity-level override is saved for email
 * @param push   {@code null} if no entity-level override is saved for push
 */
public record EntityOverride(
        @NotNull(message = "Entity is required") NotificationEntityType entity,
        Boolean email,
        Boolean push) {
}
