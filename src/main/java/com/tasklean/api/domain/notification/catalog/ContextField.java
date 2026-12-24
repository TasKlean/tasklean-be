package com.tasklean.api.domain.notification.catalog;

/**
 * A field of {@link NotificationContext}. An event declares which of these it fills, so what a
 * notification carries is part of the catalog rather than a convention in each producer.
 *
 * <p>A declared field is <em>mandatory</em>: the dispatcher drops an occurrence that left one out,
 * so a field some occurrences cannot supply must not be declared, however often it is there. A
 * producer is free to fill an undeclared field anyway, and should.
 */
public enum ContextField {

    /** The group the event belongs to. Every event but an {@code ACCOUNT} one. */
    GROUP,

    /** Who caused it. Absent from the sweeps and from a hand-back between rounds. */
    ACTOR,

    /** The task it is about. */
    TASK,

    /**
     * The round it is about, as the round's due date. Declarable only by an event a due date is
     * what causes - a one-off task has none, so neither does a round of it.
     */
    DUE_DATE,

    /**
     * How the task repeats, for copy that says "for this day/week/month". Never declared: a one-off
     * task does not repeat, so this is filled when there is a cadence and absent otherwise.
     */
    RECURRENCE,

    /** The membership it happened to, for {@link RecipientRule#SELF}. */
    TARGET,

    /** The memberships with a claim on it, for {@link RecipientRule#STAKE}. */
    STAKE,

    /** Which fields an update moved, by name. */
    CHANGED_FIELDS,

    /**
     * How many tasks the event is about. For an event raised once over several tasks rather than
     * once per task, so it names no single one and {@link #TASK} is absent.
     */
    TASK_COUNT,

    /** The device a sign-in came from, for an {@code ACCOUNT} notice about one. */
    DEVICE
}
