package com.tasklean.api.domain.notification.catalog;

/**
 * A way of reaching somebody that they can switch off. In-app is deliberately absent: the record
 * is always written, so a notification is never lost, only quiet.
 */
public enum NotificationChannel {

    EMAIL,
    PUSH
}
