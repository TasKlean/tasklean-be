package com.tasklean.api.domain.notificationsettings.dto;

import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import jakarta.validation.constraints.NotNull;

/**
 * An override of one event, the most specific level there is.
 *
 * @param event which event
 * @param email {@code null} if no override is wanted for email
 * @param push  {@code null} if no override is wanted for push
 */
public record EventOverride(
        @NotNull(message = "Event is required") NotificationEvent event,
        Boolean email,
        Boolean push) {
}
