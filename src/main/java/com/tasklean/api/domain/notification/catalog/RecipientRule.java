package com.tasklean.api.domain.notification.catalog;

/**
 * How an event's audience is derived. There is no default: an unassigned task coming due concerns
 * the whole group, while a completion concerns only the people with a claim on it.
 */
public enum RecipientRule {

    /** The one person the event happened to, named by the context's target membership. */
    SELF,

    /** Whoever has a claim on it — assignee, default assignee, creator, whoever recorded a round. */
    STAKE,

    /** Every active member of the group. */
    GROUP,

    /** The group's active admins only. */
    ADMINS,

    /** The target membership, falling back to the whole group when there is none. */
    SELF_ELSE_GROUP
}
