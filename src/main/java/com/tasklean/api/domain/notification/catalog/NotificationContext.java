package com.tasklean.api.domain.notification.catalog;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.task.RecurrenceType;
import lombok.Builder;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * What a notification carries about the occurrence that raised it: references for the client to
 * link to, and a snapshot of the names to show.
 *
 * <p>Snapshotted rather than looked up, for two reasons. A consumer needs no database, so it can
 * live outside this process; and a task that is later renamed or deleted cannot retroactively
 * rewrite a notification somebody already received, so the stored record still agrees with the
 * email that was sent at the time.
 *
 * <p>No rendered text. The client builds the sentence from these fields, which is what makes it
 * translatable — recovering who did what to which task out of a finished sentence would mean
 * re-parsing the structure that rendering threw away.
 *
 * @param groupUid        the group's public uid
 * @param groupName       the group's name as it read at the time
 * @param actorMemberUid  the membership of whoever caused it; null for a sweep
 * @param actorName       that person's name as it read at the time
 * @param taskUid         the task's public uid
 * @param taskName        the task's name as it read at the time
 * @param dueDate         the day the round was due, on the clock named by {@code dueZone}
 * @param dueTime         the time of day it was due, or null where none was chosen
 * @param dueZone         the IANA zone the two above are written on, so a reader needs no lookup
 * @param recurrenceType  how the task repeats, for copy that names the period
 * @param targetMemberUid the membership the event happened to
 * @param targetName      that person's name as it read at the time
 * @param stakeMemberUids the memberships with a claim on the task
 * @param changedFields   which fields an update moved, by their request-DTO names
 * @param taskCount       how many tasks one event is about, where it is about several
 * @param deviceName      the device an account notice is about, as the sign-in reported it
 * @param ipAddress       the address that device signed in from; null when it could not be read
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
// toBuilder, so a reader's copy is made by changing the one field that differs rather than by
// naming every other - which would quietly drop any field added here later.
@Builder(toBuilder = true)
public record NotificationContext(
        String groupUid,
        String groupName,
        String actorMemberUid,
        String actorName,
        String taskUid,
        String taskName,
        LocalDate dueDate,
        LocalTime dueTime,
        String dueZone,
        // Read as null rather than thrown on, for the same reason the event is a string: a stored
        // document must outlive a value its enum no longer declares.
        @JsonFormat(with = JsonFormat.Feature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
        RecurrenceType recurrenceType,
        String targetMemberUid,
        String targetName,
        Set<String> stakeMemberUids,
        List<String> changedFields,
        // One event covers several tasks rather than one each: a departing member can be holding
        // twenty, and twenty notifications would bury everything else the admins have.
        Integer taskCount,
        // Kept rather than held back, and consistent with the audit trail, which keeps an address
        // and shows it only to the subject - a notification being self-scoped, so is this.
        String deviceName,
        String ipAddress) {

    /**
     * Which context fields this occurrence actually filled.
     *
     * @return the fields present, for checking against what the event declares
     */
    @JsonIgnore
    public Set<ContextField> filledFields() {
        Set<ContextField> filled = EnumSet.noneOf(ContextField.class);
        if (groupUid != null) {
            filled.add(ContextField.GROUP);
        }
        if (actorMemberUid != null) {
            filled.add(ContextField.ACTOR);
        }
        if (taskUid != null) {
            filled.add(ContextField.TASK);
        }
        if (dueDate != null) {
            filled.add(ContextField.DUE_DATE);
        }
        if (recurrenceType != null) {
            filled.add(ContextField.RECURRENCE);
        }
        if (targetMemberUid != null) {
            filled.add(ContextField.TARGET);
        }
        if (stakeMemberUids != null && !stakeMemberUids.isEmpty()) {
            filled.add(ContextField.STAKE);
        }
        if (changedFields != null && !changedFields.isEmpty()) {
            filled.add(ContextField.CHANGED_FIELDS);
        }
        if (taskCount != null) {
            filled.add(ContextField.TASK_COUNT);
        }
        if (deviceName != null) {
            filled.add(ContextField.DEVICE);
        }
        return filled;
    }
}
