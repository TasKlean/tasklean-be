package com.tasklean.api.domain.notificationsettings;

/**
 * How often a channel delivers. Only {@link #IMMEDIATE} exists: the column is here so that adding
 * a digest later is a code change rather than a schema change to a table users already have rows
 * in. A digest also needs a holding buffer and a multi-item template, neither of which exists.
 */
public enum NotificationCadence {

    IMMEDIATE
}
