package com.tasklean.api.domain.task;

import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.notification.catalog.ContextField;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.NotificationHandoff;
import com.tasklean.api.domain.taskcompletion.TaskCompletion;
import com.tasklean.api.domain.user.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * What a task notification carries. The dispatcher drops an occurrence that left out a field its
 * event declares, and it does so at runtime with nothing but a log line, so every method here is
 * checked against the catalog rather than against a literal.
 */
@ExtendWith(MockitoExtension.class)
class TaskNotificationsTest {

    private static final LocalDate DUE = LocalDate.of(2026, 3, 4);

    @Mock
    private NotificationHandoff notificationHandoff;

    @InjectMocks
    private TaskNotifications taskNotifications;

    // ------------------------------------------------------------------ the declared contract

    @Test
    void everyTaskEvent_fillsWhatTheCatalogDeclares() {
        record Raise(String name, Runnable call) { }
        List<Raise> raises = List.of(
                new Raise("assigned", () -> taskNotifications.assigned(task(), member(1L), member(2L))),
                new Raise("unassigned", () -> taskNotifications.unassigned(task(), member(1L), member(2L))),
                new Raise("updated", () -> taskNotifications.updated(task(), member(1L), List.of("name"))),
                new Raise("claimed", () -> taskNotifications.claimed(task(), member(1L))),
                new Raise("nudged", () -> taskNotifications.nudged(task(), member(1L), member(2L))),
                new Raise("handedBack", () -> taskNotifications.handedBack(task(), member(2L))),
                new Raise("released", () -> taskNotifications.released(group(), member(1L), 3)),
                new Raise("archived", () -> taskNotifications.archived(task(), member(1L))),
                new Raise("deleted", () -> taskNotifications.deleted(task(), member(1L))),
                new Raise("roundCompleted", () -> taskNotifications.roundCompleted(round(DUE), member(1L))),
                new Raise("roundSkipped", () -> taskNotifications.roundSkipped(round(DUE), member(1L))),
                new Raise("roundUndone", () -> taskNotifications.roundUndone(round(DUE), member(1L))),
                new Raise("roundMissed", () -> taskNotifications.roundMissed(round(DUE))));

        for (Raise raise : raises) {
            raise.call().run();
        }

        ArgumentCaptor<NotificationEvent> event = ArgumentCaptor.forClass(NotificationEvent.class);
        ArgumentCaptor<NotificationContext> context =
                ArgumentCaptor.forClass(NotificationContext.class);
        verify(notificationHandoff, times(raises.size()))
                .raiseGroupNotification(event.capture(), context.capture());

        for (int i = 0; i < raises.size(); i++) {
            Set<ContextField> declared = event.getAllValues().get(i).getContext();
            Set<ContextField> filled = context.getAllValues().get(i).filledFields();
            assertThat(filled)
                    .as("%s raises %s, which declares %s", raises.get(i).name(),
                            event.getAllValues().get(i), declared)
                    .containsAll(declared);
        }
    }

    @Test
    void everyRoundEvent_onAOneOffTask_stillFillsWhatItsEventDeclares() {
        // The regression this exists for: a one-off has no cadence and its round has no due date,
        // so an event declaring either would be dropped for every task that never repeats.
        taskNotifications.roundCompleted(oneOffRound(), member(1L));
        taskNotifications.claimed(oneOffTask(), member(1L));

        ArgumentCaptor<NotificationEvent> event = ArgumentCaptor.forClass(NotificationEvent.class);
        ArgumentCaptor<NotificationContext> context =
                ArgumentCaptor.forClass(NotificationContext.class);
        verify(notificationHandoff, times(2))
                .raiseGroupNotification(event.capture(), context.capture());

        for (int i = 0; i < 2; i++) {
            assertThat(context.getAllValues().get(i).filledFields())
                    .as("%s on a one-off task", event.getAllValues().get(i))
                    .containsAll(event.getAllValues().get(i).getContext());
        }
    }

    // ------------------------------------------------------------------ the snapshot

    @Test
    void assigned_always_snapshotsTheNamesRatherThanOnlyTheRefs() {
        taskNotifications.assigned(task(), member(1L), member(2L));

        // The names travel with the event, so renaming the task or the group later cannot rewrite
        // what somebody already received.
        NotificationContext context = captured();
        assertThat(context.taskName()).isEqualTo("Take the bins out");
        assertThat(context.groupName()).isEqualTo("Flat 3B");
        assertThat(context.actorName()).isEqualTo("Member 1");
        assertThat(context.targetName()).isEqualTo("Member 2");
    }

    @Test
    void handedBack_always_namesNoActor() {
        taskNotifications.handedBack(task(), member(2L));

        // Nobody did this: it followed from the round ending, so there is no actor to drop and
        // the person it went to has to hear it.
        assertThat(captured().actorMemberUid()).isNull();
        assertThat(captured().targetMemberUid()).isEqualTo("gm-2");
    }

    @Test
    void roundMissed_always_carriesTheRoundItWroteOff() {
        taskNotifications.roundMissed(round(DUE));

        assertThat(captured().dueDate()).isEqualTo(DUE);
    }

    // ------------------------------------------------------------------ the stake set

    @Test
    void archived_always_namesEverybodyWithAClaimOnIt() {
        Task task = task();
        task.setAssignedTo(member(1L));
        task.setDefaultAssignee(member(2L));
        task.setCreatedBy(member(3L));

        taskNotifications.archived(task, member(1L));

        assertThat(captured().stakeMemberUids()).containsExactlyInAnyOrder("gm-1", "gm-2", "gm-3");
    }

    @Test
    void roundCompleted_always_countsWhoeverTheRoundWasAttributedTo() {
        TaskCompletion round = round(DUE);
        round.getTask().setCreatedBy(member(3L));
        round.setAttributedTo(member(7L));

        taskNotifications.roundCompleted(round, member(7L));

        assertThat(captured().stakeMemberUids()).contains("gm-7");
    }

    @Test
    void archived_oneMemberHoldingEveryRole_namesThemOnce() {
        Task task = task();
        task.setAssignedTo(member(1L));
        task.setDefaultAssignee(member(1L));
        task.setCreatedBy(member(1L));

        taskNotifications.archived(task, member(9L));

        // A set, so the same person wearing three hats is still one recipient. An empty one would
        // be dropped by the dispatcher, which a task always having a creator is what prevents.
        assertThat(captured().stakeMemberUids()).containsExactly("gm-1");
    }

    // ------------------------------------------------------------------ which edits are news

    @Test
    void updated_aFieldThatMatters_tellsThePeopleWithAClaim() {
        taskNotifications.updated(task(), member(1L),
                List.of("dueDate", "dueTime", "description"));

        // Only the fields worth telling travel, so a client cannot render "Bob changed the
        // description" from an event raised because the due date moved.
        verify(notificationHandoff).raiseGroupNotification(eq(NotificationEvent.TASK_UPDATED),
                any());
        assertThat(captured().changedFields()).containsExactly("dueDate", "dueTime");
    }

    @Test
    void updated_onlyQuietFields_raisesNothingAtAll() {
        taskNotifications.updated(task(), member(1L),
                List.of("description", "priority", "estimatedTimeMinutes", "categoryUid"));

        verifyNoInteractions(notificationHandoff);
    }

    @Test
    void updated_theAssigneeMoving_raisesNothingBecauseThatHasItsOwnEvent() {
        taskNotifications.updated(task(), member(1L),
                List.of("assignedToUid", "defaultAssigneeUid"));

        // Left in the set, one edit would tell the new holder twice - once as assigned, once as
        // updated - since both reach them.
        verifyNoInteractions(notificationHandoff);
    }

    @Test
    void updated_noFieldsAtAll_raisesNothing() {
        taskNotifications.updated(task(), member(1L), List.of());

        verifyNoInteractions(notificationHandoff);
    }

    // ------------------------------------------------------------------ fixtures

    private NotificationContext captured() {
        ArgumentCaptor<NotificationContext> context =
                ArgumentCaptor.forClass(NotificationContext.class);
        verify(notificationHandoff, atLeastOnce())
                .raiseGroupNotification(any(), context.capture());
        return context.getValue();
    }

    private Group group() {
        return Group.builder().idGroup(10L).uid("grp-1").name("Flat 3B").build();
    }

    private Task task() {
        return Task.builder()
                .idTask(1L)
                .uid("tsk-1")
                .name("Take the bins out")
                .recurrenceType(RecurrenceType.WEEKLY)
                .createdBy(member(3L))
                .group(group())
                .build();
    }

    private Task oneOffTask() {
        Task task = task();
        task.setRecurrenceType(null);
        return task;
    }

    private TaskCompletion round(LocalDate due) {
        return TaskCompletion.builder().uid("tc-1").task(task()).dueDate(due)
                .attributedTo(member(1L)).build();
    }

    private TaskCompletion oneOffRound() {
        return TaskCompletion.builder().uid("tc-2").task(oneOffTask()).dueDate(null)
                .attributedTo(member(1L)).build();
    }

    private GroupMember member(Long id) {
        return GroupMember.builder()
                .idGroupMember(id)
                .uid("gm-" + id)
                .user(User.builder().idUser(id).name("Member " + id).build())
                .build();
    }
}
