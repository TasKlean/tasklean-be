package com.tasklean.api.domain.notification.catalog;

import lombok.Getter;

import java.util.Set;

import static com.tasklean.api.domain.notification.catalog.ContextField.ACTOR;
import static com.tasklean.api.domain.notification.catalog.ContextField.CHANGED_FIELDS;
import static com.tasklean.api.domain.notification.catalog.ContextField.DEVICE;
import static com.tasklean.api.domain.notification.catalog.ContextField.DUE_DATE;
import static com.tasklean.api.domain.notification.catalog.ContextField.GROUP;
import static com.tasklean.api.domain.notification.catalog.ContextField.STAKE;
import static com.tasklean.api.domain.notification.catalog.ContextField.TARGET;
import static com.tasklean.api.domain.notification.catalog.ContextField.TASK;
import static com.tasklean.api.domain.notification.catalog.ContextField.TASK_COUNT;

/**
 * Every notification the app raises, and everything that is true of it: what it is about, whether
 * a user may switch it off, who hears it, which channels carry it by default, what context it
 * travels with, and whether a failed publish fails the request that caused it.
 *
 * <p>The one place events are declared. Adding or removing one touches no schema, no queue
 * topology and no API shape — the settings tables store a name, so the catalog stays data.
 */
@Getter
public enum NotificationEvent {

    // ---------- TASK ----------

    /** A task's own fields changed. Category, tags and the photo are deliberately not notified. */
    TASK_UPDATED(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.STAKE),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TASK, STAKE, CHANGED_FIELDS)
    ),

    /** Somebody was given a task. The strongest event in the app. */
    TASK_ASSIGNED(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.SELF),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TASK, TARGET)
    ),

    /**
     * A task stopped being somebody's. Raised to whoever held it, where a holder is replaced or the
     * task is released outright - never by a round ending, which is TASK_HANDED_BACK, and never by
     * a membership ending, which is TASK_RELEASED. It names the previous holder rather than the new
     * one: a notification carries one person, and this is about the person it left.
     */
    TASK_UNASSIGNED(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.SELF),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TASK, TARGET)
    ),

    /** An assignee took a task on, so the group knows somebody is on it. */
    TASK_CLAIMED(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.GROUP),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TASK)
    ),


    /** A round ended and the task went back to whoever it normally belongs to. */
    TASK_HANDED_BACK(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.SELF),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, TASK, TARGET)
    ),


    /**
     * A membership ended and its tasks came loose. Raised once over all of them, naming how many
     * and who they belonged to rather than one task - somebody can be holding twenty, and twenty
     * notifications would bury everything else the admins have. Which tasks is a board read away.
     */
    TASK_RELEASED(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.ADMINS),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, TARGET, TASK_COUNT),
            // An admin who removed somebody still has to reassign what they were holding.
            true
    ),

    /** A task was retired. */
    TASK_ARCHIVED(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.STAKE),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TASK, STAKE)
    ),

    /** A task was deleted. */
    TASK_DELETED(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.STAKE),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TASK, STAKE)
    ),

    /** A member nudged the assignee to complete the task. */
    TASK_NUDGED(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.SELF),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TASK, TARGET)
    ),

    /** A task is coming due soon. Raised by a sweep, so there is no actor. */
    TASK_DUE_SOON(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.SELF_ELSE_GROUP),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, TASK, TARGET, DUE_DATE)
    ),

    /** A task has reached its due instant. Raised by a sweep, so there is no actor. */
    TASK_DUE_NOW(
            NotificationEntityType.TASK,
            Set.of(RecipientRule.SELF_ELSE_GROUP),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, TASK, TARGET, DUE_DATE)
    ),

    // ---------- TASK_COMPLETION ----------

    /** A round was recorded as done. */
    ROUND_COMPLETED(
            NotificationEntityType.TASK_COMPLETION,
            Set.of(RecipientRule.STAKE),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TASK, STAKE)
    ),

    /** A round was skipped. */
    ROUND_SKIPPED(
            NotificationEntityType.TASK_COMPLETION,
            Set.of(RecipientRule.STAKE),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TASK, STAKE)
    ),


    /** A round went by and nobody did it. */
    ROUND_MISSED(
            NotificationEntityType.TASK_COMPLETION,
            Set.of(RecipientRule.STAKE, RecipientRule.ADMINS),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, TASK, STAKE, DUE_DATE)
    ),

    /** A recorded round was undone, putting the task back on the board. */
    ROUND_UNDONE(
            NotificationEntityType.TASK_COMPLETION,
            Set.of(RecipientRule.STAKE),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TASK, STAKE)
    ),

    // ---------- GROUP ----------
    // None of these declares ACTOR, and neither does a membership event somebody else causes. A
    // platform admin reaches every one of them from outside the group - adding a member is
    // SUPER_ADMIN only - so there is no acting membership to name, and a declared field that is
    // absent is dropped. The producer still fills it whenever the caller is a member themselves.
    // MEMBER_JOINED and MEMBER_LEFT are the exception: the actor there is the subject, who is a
    // member by definition.

    /** The group was renamed, or its photo changed. */
    GROUP_UPDATED(
            NotificationEntityType.GROUP,
            Set.of(RecipientRule.GROUP),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, CHANGED_FIELDS)
    ),

    /** The invite code was rotated, so the old one has stopped working. */
    INVITE_CODE_ROTATED(
            NotificationEntityType.GROUP,
            Set.of(RecipientRule.ADMINS),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP)
    ),

    /** The group was deleted, so everybody's tasks in it are gone. */
    GROUP_DELETED(
            NotificationEntityType.GROUP,
            Set.of(RecipientRule.GROUP),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP)
    ),

    // ---------- GROUP_MEMBER ----------

    /** Somebody let themselves in with the invite code. */
    MEMBER_JOINED(
            NotificationEntityType.GROUP_MEMBER,
            Set.of(RecipientRule.GROUP),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TARGET)
    ),

    /** An admin added somebody, who did not ask to be added. */
    MEMBER_ADDED(
            NotificationEntityType.GROUP_MEMBER,
            Set.of(RecipientRule.SELF, RecipientRule.GROUP),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, TARGET)
    ),

    /** Somebody left of their own accord. */
    MEMBER_LEFT(
            NotificationEntityType.GROUP_MEMBER,
            Set.of(RecipientRule.GROUP),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, ACTOR, TARGET)
    ),

    /**
     * An admin removed somebody. The only event that reaches a membership which has already ended:
     * being removed is the one piece of group news the person removed cannot learn any other way,
     * and by the time the dispatch runs they are off the roster every other rule is drawn from.
     */
    MEMBER_REMOVED(
            NotificationEntityType.GROUP_MEMBER,
            Set.of(RecipientRule.SELF, RecipientRule.GROUP),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, TARGET),
            false,
            true
    ),

    /** Somebody was promoted or demoted. */
    MEMBER_ROLE_CHANGED(
            NotificationEntityType.GROUP_MEMBER,
            Set.of(RecipientRule.SELF),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, TARGET)
    ),

    /** The longest-standing survivor inherited the group, without asking for it. */
    MEMBER_INHERITED_ADMIN(
            NotificationEntityType.GROUP_MEMBER,
            Set.of(RecipientRule.SELF),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, TARGET)
    ),

    /** A former member was let back in on their original membership. */
    MEMBER_READMITTED(
            NotificationEntityType.GROUP_MEMBER,
            Set.of(RecipientRule.SELF, RecipientRule.GROUP),
            Set.of(NotificationChannel.PUSH),
            Set.of(GROUP, TARGET)
    ),

    // ---------- ACCOUNT ----------
    // Not configurable, email only, always to the subject.
    // The failsRequest is deliverability: true -> fails request, false -> carries on

    /** The code a registration is waiting for. */
    VERIFICATION_CODE_SENT(true),
    /**
     * The same code, asked for again. Advisory, unlike the first one: the resend endpoint is a
     * silent no-op for an unknown or already-verified address, so failing loudly for the addresses
     * that do exist is the difference a caller needs to tell them apart.
     */
    VERIFICATION_CODE_RESENT(false),
    /** The account is ready to use. */
    WELCOME(false),
    /** Registration was attempted on an address that already has an account. */
    REGISTRATION_ON_EXISTING_EMAIL(true),
    /** The reset link. Advisory because the enumeration-safe path has a branch that sends nothing. */
    PASSWORD_RESET_LINK(false),
    /** A reset was asked for on an account that only signs in with Google. */
    PASSWORD_RESET_ON_GOOGLE_ACCOUNT(false),
    /** The password changed. */
    PASSWORD_CHANGED(false),
    /** A password was set on an account that had only Google. */
    PASSWORD_SET(false),
    /** Google was linked to the account. */
    GOOGLE_LINKED(false),
    /** Google was unlinked from the account. */
    GOOGLE_UNLINKED(false),
    /** The account was deactivated. */
    ACCOUNT_DEACTIVATED(false),
    /** Two-factor was turned on. */
    TWO_FACTOR_ENABLED(false),
    /** Two-factor was turned off. */
    TWO_FACTOR_DISABLED(false),
    /** The recovery codes were replaced. */
    RECOVERY_CODES_REGENERATED(false),
    /** A recovery code was spent to sign in. */
    RECOVERY_CODE_USED(false),
    /** A sign-in from a device the account had not used before. */
    NEW_DEVICE_SIGN_IN(false, Set.of(DEVICE));


    /** What the event is about, and the subject it is grouped under on the settings screen. */
    private final NotificationEntityType entity;

    /** Whether a user may switch this event off: {@code USER} if so, {@code ACCOUNT} if not. */
    private final NotificationClass notificationClass;

    /** How the audience is derived. Several rules are applied as a union. */
    private final Set<RecipientRule> recipients;

    // Push is on for every group event, the browser prompt being the real opt-in; email is off,
    // a message per event being a different proposition that cadence covers instead.
    private final Set<NotificationChannel> defaultChannels;

    /** The context fields a producer must fill when raising this event. */
    private final Set<ContextField> context;

    // False almost everywhere - nobody needs their own action read back to them - and true only
    // where the notification is about a side effect its actor did not ask for.
    /** Whether whoever caused the event also hears about it. */
    private final boolean includeActor;

    /** Whether a failed publish fails the request that raised the event. */
    private final boolean failsRequest;

    // True for MEMBER_REMOVED alone. Every recipient rule is drawn from the group's active roster,
    // so an event about a membership that has just ended cannot otherwise reach its own subject.
    /** Whether the target is notified even though their membership has already ended. */
    private final boolean reachesDepartedSubject;

    NotificationEvent(NotificationEntityType entity, Set<RecipientRule> recipients,
                      Set<NotificationChannel> defaultChannels, Set<ContextField> context) {
        this(entity, recipients, defaultChannels, context, false);
    }

    NotificationEvent(NotificationEntityType entity, Set<RecipientRule> recipients,
                      Set<NotificationChannel> defaultChannels, Set<ContextField> context,
                      boolean includeActor) {
        this(entity, recipients, defaultChannels, context, includeActor, false);
    }

    NotificationEvent(NotificationEntityType entity, Set<RecipientRule> recipients,
                      Set<NotificationChannel> defaultChannels, Set<ContextField> context,
                      boolean includeActor, boolean reachesDepartedSubject) {
        this.reachesDepartedSubject = reachesDepartedSubject;
        this.entity = entity;
        this.notificationClass = NotificationClass.USER;
        this.recipients = recipients;
        this.defaultChannels = defaultChannels;
        this.context = context;
        this.includeActor = includeActor;
        // A group event never fails the request that raised it: the task was already saved.
        this.failsRequest = false;
    }

    NotificationEvent(boolean failsRequest) {
        this(failsRequest, Set.of());
    }

    // An ACCOUNT event is fixed in everything but its deliverability and the one notice that is
    // about a device, so the rest is set here rather than repeated sixteen times.
    NotificationEvent(boolean failsRequest, Set<ContextField> context) {
        this.entity = NotificationEntityType.ACCOUNT;
        this.notificationClass = NotificationClass.ACCOUNT;
        this.recipients = Set.of(RecipientRule.SELF);
        this.defaultChannels = Set.of(NotificationChannel.EMAIL);
        this.context = context;
        this.includeActor = true;
        this.failsRequest = failsRequest;
        this.reachesDepartedSubject = false;
    }

    /**
     * Which channels this event may ever use. Derived from the class rather than declared: a
     * group event is offered on both, an account notice is email only.
     *
     * @return the channels a user may switch on
     */
    public Set<NotificationChannel> getEligibleChannels() {
        return notificationClass == NotificationClass.ACCOUNT
                ? Set.of(NotificationChannel.EMAIL)
                : Set.of(NotificationChannel.EMAIL, NotificationChannel.PUSH);
    }

    /**
     * Whether this event leaves its recipient unable to open the group it is about, so the way
     * out of it has to be the account screen rather than that group's own settings.
     *
     * <p>Derived rather than declared, like {@link #getEligibleChannels()}: it is true of exactly
     * the two events that end somebody's access, and a seventh positional flag on the
     * constructors would read worse than naming them. The notification service answers the same
     * question for its email, so the two must agree.
     *
     * @return {@code true} for {@code GROUP_DELETED} and {@code MEMBER_REMOVED}
     */
    public boolean leavesGroupUnreachable() {
        return this == GROUP_DELETED || this == MEMBER_REMOVED;
    }

    /**
     * Whether this event is configurable, and so belongs on the settings screen.
     *
     * @return {@code true} for a {@link NotificationClass#USER} event
     */
    public boolean isConfigurable() {
        return notificationClass == NotificationClass.USER;
    }

    /**
     * Looks up a stored name, tolerating one the catalog no longer has. The settings tables keep a
     * name rather than a constrained value so the catalog can change without a migration, which
     * means a read has to survive finding a event that has since been removed.
     *
     * @param name the stored name, possibly null or unknown
     * @return the matching constant, or empty if there is none
     */
    public static java.util.Optional<NotificationEvent> find(String name) {
        if (name == null) {
            return java.util.Optional.empty();
        }
        for (NotificationEvent candidate : values()) {
            if (candidate.name().equals(name)) {
                return java.util.Optional.of(candidate);
            }
        }
        return java.util.Optional.empty();
    }
}
