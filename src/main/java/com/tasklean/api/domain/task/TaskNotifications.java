package com.tasklean.api.domain.task;

import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.NotificationHandoff;
import com.tasklean.api.domain.taskcompletion.TaskCompletion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What every task notification carries, in one place: the occurrence snapshot, the set of people
 * with a claim on the task, and which edits are worth telling anybody about.
 *
 * <p>Its own component because five services and sweeps raise task events and all of them need the
 * same three things. The raise was never the duplication - {@link NotificationHandoff} already owns
 * when the hand-off happens - but building the context was, and so was the stake rule.
 */
@Component
@RequiredArgsConstructor
public class TaskNotifications {

    // The edits worth a notification: each changes what somebody has to do, or when. Description,
    // priority and the time estimate move quietly, and the assignment fields are out because they
    // have events of their own - left in, one edit would tell the new holder twice.
    private static final Set<String> NOTIFIABLE_FIELDS =
            Set.of("name", "dueDate", "dueTime", "recurrenceType", "requiresPhotoProof", "status");

    private final NotificationHandoff notificationHandoff;

    /**
     * Tells somebody a task is now theirs.
     *
     * @param task     the task, as it was saved
     * @param actor    whoever handed it over
     * @param assignee the member it was handed to
     */
    public void assigned(Task task, GroupMember actor, GroupMember assignee) {
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_ASSIGNED,
                context(task, actor).targetMemberUid(assignee.getUid())
                        .targetName(nameOf(assignee)).build());
    }

    /**
     * Tells whoever held a task that it has stopped being theirs, whether it went to somebody else
     * or to nobody. It names the previous holder rather than the new one, being about the person it
     * left.
     *
     * @param task           the task, as it was saved
     * @param actor          whoever took it off them
     * @param previousHolder the member who had it until now
     */
    public void unassigned(Task task, GroupMember actor, GroupMember previousHolder) {
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_UNASSIGNED,
                context(task, actor).targetMemberUid(previousHolder.getUid())
                        .targetName(nameOf(previousHolder)).build());
    }

    /**
     * Tells the people with a claim on a task that it changed - but only if one of the fields that
     * matter moved. An edit that touched nothing else raises nothing at all.
     *
     * @param task          the task, as it was saved
     * @param actor         whoever edited it
     * @param changedFields every field the edit moved, by its request-DTO name
     */
    public void updated(Task task, GroupMember actor, List<String> changedFields) {
        List<String> worthTelling = changedFields.stream().filter(NOTIFIABLE_FIELDS::contains)
                .toList();
        if (worthTelling.isEmpty()) {
            return;
        }
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_UPDATED,
                context(task, actor).stakeMemberUids(stakeOf(task))
                        .changedFields(worthTelling).build());
    }

    /**
     * Tells the group somebody has taken a task on.
     *
     * @param task  the task, as it was saved
     * @param actor the member who took it
     */
    public void claimed(Task task, GroupMember actor) {
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_CLAIMED,
                context(task, actor).build());
    }

    /**
     * Tells whoever holds a task that somebody else is waiting on it.
     *
     * @param task     the task, as it stands
     * @param actor    the member doing the nudging
     * @param assignee the member holding it
     */
    public void nudged(Task task, GroupMember actor, GroupMember assignee) {
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_NUDGED,
                context(task, actor).targetMemberUid(assignee.getUid())
                        .targetName(nameOf(assignee)).build());
    }

    /**
     * Tells whoever a task normally belongs to that a round has ended and it is back with them.
     * There is no actor: the hand-back is a consequence of the round ending, not an act.
     *
     * @param task  the task, as it was saved
     * @param owner the member it went back to
     */
    public void handedBack(Task task, GroupMember owner) {
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_HANDED_BACK,
                context(task, null).targetMemberUid(owner.getUid())
                        .targetName(nameOf(owner)).build());
    }

    /**
     * Tells the admins that a departing member's tasks need picking up. Raised once over all of
     * them: the count and the person are what an admin acts on, and one notification per task
     * would bury the rest of their list when somebody holding twenty leaves.
     *
     * @param group     the group whose tasks came loose
     * @param departing the membership that ended
     * @param count     how many tasks were handed back; nothing is raised for none
     */
    public void released(Group group, GroupMember departing, int count) {
        if (count == 0) {
            return;
        }
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_RELEASED,
                NotificationContext.builder()
                        .groupUid(group.getUid())
                        .groupName(group.getName())
                        .targetMemberUid(departing.getUid())
                        .targetName(nameOf(departing))
                        .taskCount(count)
                        .build());
    }

    /**
     * Tells the people with a claim on a task that it has been retired.
     *
     * @param task  the task, as it was saved
     * @param actor whoever archived it
     */
    public void archived(Task task, GroupMember actor) {
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_ARCHIVED,
                context(task, actor).stakeMemberUids(stakeOf(task)).build());
    }

    /**
     * Tells the people with a claim on a task that it is gone. Raised before the delete, so the
     * snapshot still reads.
     *
     * @param task  the task about to be deleted
     * @param actor whoever deleted it
     */
    public void deleted(Task task, GroupMember actor) {
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_DELETED,
                context(task, actor).stakeMemberUids(stakeOf(task)).build());
    }

    /**
     * Tells the people with a claim on a task that a round of it was done.
     *
     * @param round the round, as it was saved
     * @param actor whoever recorded it
     */
    public void roundCompleted(TaskCompletion round, GroupMember actor) {
        raiseRound(NotificationEvent.ROUND_COMPLETED, round, actor);
    }

    /**
     * Tells the people with a claim on a task that a round of it was written off deliberately.
     *
     * @param round the round, as it was saved
     * @param actor whoever skipped it
     */
    public void roundSkipped(TaskCompletion round, GroupMember actor) {
        raiseRound(NotificationEvent.ROUND_SKIPPED, round, actor);
    }

    /**
     * Tells the people with a claim on a task that a recorded round has been taken back, so the
     * task is waiting again.
     *
     * @param round the round, as it stood before being undone
     * @param actor whoever undid it
     */
    public void roundUndone(TaskCompletion round, GroupMember actor) {
        raiseRound(NotificationEvent.ROUND_UNDONE, round, actor);
    }

    /**
     * Tells the people with a claim on a task, and the group's admins, that a round went by and
     * nobody did it. Raised by a sweep, so there is no actor - and only ever for a dated round,
     * which is what lets this event declare the due date when the others cannot.
     *
     * @param round the written-off round, as it was saved
     */
    public void roundMissed(TaskCompletion round) {
        raiseRound(NotificationEvent.ROUND_MISSED, round, null);
    }

    private void raiseRound(NotificationEvent event, TaskCompletion round, GroupMember actor) {
        Task task = round.getTask();
        notificationHandoff.raiseGroupNotification(event,
                context(task, actor)
                        .dueDate(round.getDueDate())
                        // The round stores only its day, so the time of day is the task's own -
                        // the one a board shows for it and the only one there is to state.
                        .dueTime(task.getDueTime())
                        .dueZone(task.getGroup().getTimeZone())
                        .stakeMemberUids(stakeOf(task, round.getAttributedTo()))
                        .build());
    }

    // The occurrence as every task notification needs it: the group and task it is about, who
    // caused it, and how it repeats. Snapshotted, so a later rename cannot rewrite what somebody
    // already received. The recurrence is filled whenever there is one and simply absent on a
    // one-off, which is why no event may declare it.
    private NotificationContext.NotificationContextBuilder context(Task task, GroupMember actor) {
        return NotificationContext.builder()
                .groupUid(task.getGroup().getUid())
                .groupName(task.getGroup().getName())
                .actorMemberUid(actor == null ? null : actor.getUid())
                .actorName(actor == null ? null : nameOf(actor))
                .taskUid(task.getUid())
                .taskName(task.getName())
                .recurrenceType(task.getRecurrenceType());
    }

    // Whoever has a claim on the task, per N16a: the member holding this round, whose task it
    // normally is, and who created it - plus, for a round, the member it was attributed to. Never
    // empty, a task always having a creator, which is what keeps STAKE satisfiable.
    private Set<String> stakeOf(Task task, GroupMember... alsoClaiming) {
        return Stream.concat(
                        Stream.of(task.getAssignedTo(), task.getDefaultAssignee(), task.getCreatedBy()),
                        Stream.of(alsoClaiming))
                .filter(Objects::nonNull)
                .map(GroupMember::getUid)
                .collect(Collectors.toUnmodifiableSet());
    }

    private String nameOf(GroupMember member) {
        return member.getUser().getName();
    }
}
