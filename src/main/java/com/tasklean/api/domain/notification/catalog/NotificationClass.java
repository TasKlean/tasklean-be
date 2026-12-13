package com.tasklean.api.domain.notification.catalog;

/**
 * Whether an event is configurable. {@code USER} events obey the settings matrix; {@code ACCOUNT}
 * events are security and sign-in notices that are never offered as a setting, so a user cannot
 * switch off the mail telling them their password changed.
 */
public enum NotificationClass {

    USER,
    ACCOUNT
}
