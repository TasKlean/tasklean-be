package com.tasklean.api.domain.notification;

import com.tasklean.api.domain.task.RecurrenceType;
import lombok.Builder;

import java.time.LocalDateTime;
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
 * @param dueDate         the round's due instant
 * @param recurrenceType  how the task repeats, for copy that names the period
 * @param targetMemberUid the membership the event happened to
 * @param targetName      that person's name as it read at the time
 * @param stakeMemberUids the memberships with a claim on the task
 * @param changedFields   which fields an update moved, by their request-DTO names
 */
@Builder
public record NotificationContext(
        String groupUid,
        String groupName,
        String actorMemberUid,
        String actorName,
        String taskUid,
        String taskName,
        LocalDateTime dueDate,
        RecurrenceType recurrenceType,
        String targetMemberUid,
        String targetName,
        Set<String> stakeMemberUids,
        List<String> changedFields) {
}
