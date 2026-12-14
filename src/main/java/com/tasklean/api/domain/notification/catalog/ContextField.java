package com.tasklean.api.domain.notification.catalog;

/**
 * A field of {@link NotificationContext}. An event declares which of these it fills, so what a
 * notification carries is part of the catalog rather than a convention in each producer.
 */
public enum ContextField {

    /** The group the event belongs to. Every event but an {@code ACCOUNT} one. */
    GROUP,

    /** Who caused it. Absent from the sweeps and from a hand-back between rounds. */
    ACTOR,

    /** The task it is about. */
    TASK,

    /** The round it is about, as the round's due date. */
    DUE_DATE,

    /** How the task repeats, for copy that says "for this day/week/month". */
    RECURRENCE,

    /** The membership it happened to, for {@link RecipientRule#SELF}. */
    TARGET,

    /** The memberships with a claim on it, for {@link RecipientRule#STAKE}. */
    STAKE,

    /** Which fields an update moved, by name. */
    CHANGED_FIELDS,

    /** The device a sign-in came from, for an {@code ACCOUNT} notice about one. */
    DEVICE
}
