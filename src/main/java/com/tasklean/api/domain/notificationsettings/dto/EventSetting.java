package com.tasklean.api.domain.notificationsettings.dto;

import com.tasklean.api.domain.notification.catalog.NotificationEntityType;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;

/**
 * What one event actually resolves to, after the overrides and the catalog defaults. Unlike the
 * override types these are never null: this is the answer, not a slot. Carries its entity so a
 * client can group the screen without knowing the catalog.
 *
 * @param event  the event
 * @param entity what it is about
 * @param email  whether email carries it
 * @param push   whether push carries it
 */
public record EventSetting(
        NotificationEvent event,
        NotificationEntityType entity,
        boolean email,
        boolean push) {
}
