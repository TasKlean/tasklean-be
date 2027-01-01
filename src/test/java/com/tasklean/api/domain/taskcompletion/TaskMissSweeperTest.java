package com.tasklean.api.domain.taskcompletion;

import com.tasklean.api.config.TaskSweepProperties;
import com.tasklean.api.domain.auditlog.AuditAction;
import com.tasklean.api.domain.auditlog.AuditChanges;
import com.tasklean.api.domain.auditlog.AuditEntityType;
import com.tasklean.api.domain.auditlog.AuditFieldChange;
import com.tasklean.api.domain.auditlog.AuditLogService;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.task.TaskNotifications;
import com.tasklean.api.domain.task.RecurrenceSchedule;
import com.tasklean.api.domain.task.RecurrenceType;
import com.tasklean.api.domain.task.TaskAssignmentReset;
import com.tasklean.api.domain.task.Task;
import com.tasklean.api.domain.task.TaskDue;
import com.tasklean.api.domain.task.TaskRepository;
import com.tasklean.api.domain.task.TaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TaskMissSweeperTest {

    private static final String TASK_UID = "tsk-1";
    private static final Long TASK_ID = 44L;

    @Mock
    private TaskRepository taskRepository;

    @Mock
    private TaskCompletionRepository taskCompletionRepository;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private PlatformTransactionManager transactionManager;

    // Fixed rather than the usual systemUTC spy: a deadline is now a day plus a time of day, so
    // a clock that ticks would make "earlier today" mean something different in the small hours.
    @Spy
    private Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:00:00Z"), ZoneOffset.UTC);

    @Mock
    private TaskNotifications taskNotifications;

    private final RecurrenceSchedule recurrenceSchedule = new RecurrenceSchedule();
    private final TaskAssignmentReset assignmentReset =
            new TaskAssignmentReset(mock(TaskNotifications.class));
    private final TaskSweepProperties properties = new TaskSweepProperties();

    private TaskMissSweeper sweeper;

    // Late enough that today's own round is still ahead of the sweep, so a case about days gone by
    // writes off exactly those and stops at today.
    private static final LocalTime LATE_EVENING = LocalTime.of(23, 30);

    // Built by hand rather than @InjectMocks: the schedule arithmetic, the properties and the
    // deadline rule are the real ones, since mocking them would leave the sweep's own rules
    // untested.
    @BeforeEach
    void setUp() {
        GroupClock groupClock = new GroupClock(clock);
        sweeper = new TaskMissSweeper(taskRepository, taskCompletionRepository, recurrenceSchedule,
                assignmentReset, taskNotifications, auditLogService, properties,
                groupClock, new TaskDue(groupClock), clock, transactionManager);
    }

    // ------------------------------------------------------------------ what gets written off

    @Test
    void sweepMissedRounds_roundPastItsDeadline_isRecordedAsMissed() {
        LocalDate due = today().minusDays(1);
        workListIs(TASK_UID);
        locked(recurring(due, member(7L)));

        sweeper.sweepMissedRounds();

        TaskCompletion written = savedCompletion();
        assertThat(written.getOutcome()).isEqualTo(TaskOutcome.MISSED);
        assertThat(written.getDueDate()).isEqualTo(due);
        // Attributed to whoever was on the hook, with no minutes: the work did not happen.
        assertThat(written.getAttributedTo().getIdGroupMember()).isEqualTo(7L);
        assertThat(written.getMinutes()).isNull();
    }

    @Test
    void sweepMissedRounds_unassignedChore_isAttributedToNobody() {
        workListIs(TASK_UID);
        locked(recurring(today().minusDays(1), null));

        sweeper.sweepMissedRounds();

        // A miss on a chore nobody was holding belongs to no one in particular.
        assertThat(savedCompletion().getAttributedTo()).isNull();
    }

    @Test
    void sweepMissedRounds_always_rollsTheAnchorPastTheMissedRound() {
        workListIs(TASK_UID);
        Task task = recurring(today().minusDays(1), member(7L));
        locked(task);

        sweeper.sweepMissedRounds();

        // Left where it was, the same round would be written off again every run.
        assertThat(task.getDueDate()).isAfterOrEqualTo(today());
        assertThat(task.getStatus()).isEqualTo(TaskStatus.TODO);
    }

    @Test
    void sweepMissedRounds_choreNeglectedForDays_recordsOneRoundEach() {
        workListIs(TASK_UID);
        locked(recurring(today().minusDays(4), member(7L)));

        sweeper.sweepMissedRounds();

        // Four days of neglect must not read as one missed day, or the share understates it.
        verify(taskCompletionRepository, times(4)).save(any());
        // The other path that writes a round, and the one no request is waiting on: a uid missing
        // here would break the sweep hourly and silently.
        assertThat(savedCompletion().getUid()).isNotBlank();
    }

    @Test
    void sweepMissedRounds_eachRoundWrittenOff_filesAnEntryOnTheChore() {
        workListIs(TASK_UID);
        locked(recurring(today().minusDays(4), member(7L)));

        sweeper.sweepMissedRounds();

        // One entry per round, like the history rows themselves - and on the chore, since no
        // member decided this and only the chore it belongs to can be read for it.
        verify(auditLogService, times(4)).recordEvent(eq(AuditEntityType.TASK), eq(TASK_ID),
                eq(AuditAction.TASK_MISSED), any(), any(), any());
    }

    @Test
    void sweepMissedRounds_entriesForOneChore_eachNameTheirOwnRound() {
        workListIs(TASK_UID);
        locked(recurring(today().minusDays(3), member(7L)));

        sweeper.sweepMissedRounds();

        // Written in the same second, so their own timestamps cannot tell them apart: the round
        // each one names is the only thing that says three days went by rather than one.
        ArgumentCaptor<AuditChanges> changes = ArgumentCaptor.forClass(AuditChanges.class);
        verify(auditLogService, times(3)).recordEvent(any(), any(), eq(AuditAction.TASK_MISSED),
                any(), any(), changes.capture());
        assertThat(changes.getAllValues()).flatExtracting(AuditChanges::entries).containsExactly(
                AuditFieldChange.shown("dueDate", null, today().minusDays(3)),
                AuditFieldChange.shown("dueDate", null, today().minusDays(2)),
                AuditFieldChange.shown("dueDate", null, today().minusDays(1)));
    }

    @Test
    void sweepMissedRounds_roundAlreadyRecorded_filesNoEntryForIt() {
        workListIs(TASK_UID);
        locked(recurring(today().minusDays(1), member(7L)));
        when(taskCompletionRepository.existsByTaskIdTaskAndDueDateAndIsActiveTrue(eq(TASK_ID), any()))
                .thenReturn(true);

        sweeper.sweepMissedRounds();

        // Nothing was written off, so nothing happened to record: the round was already there.
        verify(auditLogService, never()).recordEvent(any(), any(), any(), any(), any(), any());
    }

    @Test
    void sweepMissedRounds_choreNeglectedBeyondTheCap_stopsAtItAndLeavesTheRestForLaterRuns() {
        properties.setMaxRoundsPerTask(3);
        workListIs(TASK_UID);
        Task task = recurring(today().minusDays(10), member(7L));
        locked(task);

        sweeper.sweepMissedRounds();

        verify(taskCompletionRepository, times(3)).save(any());
        // Still behind, so the next run picks it up rather than one transaction writing ten rows.
        assertThat(task.getDueDate()).isBefore(today());
    }

    @Test
    void sweepMissedRounds_deadlineEarlierTheSameDay_isRecordedAsMissed() {
        LocalDate due = today();
        workListIs(TASK_UID);
        locked(recurring(due, LocalTime.of(6, 0), member(7L)));

        sweeper.sweepMissedRounds();

        // The app sends a real deadline, so a round is written off shortly after it rather than at
        // the end of its day - a 09:00 task is not still outstanding at 16:00.
        ArgumentCaptor<TaskCompletion> saved = ArgumentCaptor.forClass(TaskCompletion.class);
        verify(taskCompletionRepository).save(saved.capture());
        assertThat(saved.getValue().getDueDate()).isEqualTo(due);
        assertThat(saved.getValue().getOutcome()).isEqualTo(TaskOutcome.MISSED);
    }

    // ------------------------------------------------------------------ what is left alone

    @Test
    void sweepMissedRounds_roundNotYetDue_isLeftAlone() {
        workListIs(TASK_UID);
        locked(recurring(today(), LATE_EVENING, member(7L)));

        sweeper.sweepMissedRounds();

        verify(taskCompletionRepository, never()).save(any());
    }

    @Test
    void sweepMissedRounds_roundStillInsideItsGrace_isLeftAlone() {
        workListIs(TASK_UID);
        // Ten minutes past a half-hour grace: the deadline has gone by, but the write-off waits,
        // which is what keeps the due-now push and the missed push out of the same sweep.
        locked(recurring(today(), LocalTime.of(8, 50), member(7L)));

        sweeper.sweepMissedRounds();

        verify(taskCompletionRepository, never()).save(any());
    }

    @Test
    void sweepMissedRounds_grace_keepsARoundRecordableThatMuchLonger() {
        properties.setGrace(Duration.ofDays(2));
        workListIs(TASK_UID);
        locked(recurring(today().minusDays(1), member(7L)));

        sweeper.sweepMissedRounds();

        verify(taskCompletionRepository, never()).save(any());
    }

    @Test
    void sweepMissedRounds_choreRecordedBetweenTheWorkListAndTheLock_writesNothing() {
        workListIs(TASK_UID);
        // Somebody completed it, so the anchor has already moved into the future.
        locked(recurring(today().plusDays(6), member(7L)));

        sweeper.sweepMissedRounds();

        verify(taskCompletionRepository, never()).save(any());
    }

    @Test
    void sweepMissedRounds_anchorSittingOnARoundAlreadyRecorded_stepsPastItWithoutWriting() {
        workListIs(TASK_UID);
        Task task = recurring(today().minusDays(1), member(7L));
        locked(task);
        when(taskCompletionRepository.existsByTaskIdTaskAndDueDateAndIsActiveTrue(eq(TASK_ID), any()))
                .thenReturn(true);

        sweeper.sweepMissedRounds();

        // Writing anyway would breach uq_tc_task_due and cost the whole chore's sweep.
        verify(taskCompletionRepository, never()).save(any());
        assertThat(task.getDueDate()).isAfterOrEqualTo(today());
    }

    @Test
    void sweepMissedRounds_choreVanishingBeforeTheLock_isSkipped() {
        workListIs(TASK_UID);
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.empty());

        sweeper.sweepMissedRounds();

        verify(taskCompletionRepository, never()).save(any());
    }

    @Test
    void sweepMissedRounds_nothingDue_readsNothingFurther() {
        when(taskRepository.findUidsWithRoundPast(any(), any(), any(), any())).thenReturn(List.of());

        sweeper.sweepMissedRounds();

        verify(taskRepository, never()).findForUpdateByUid(any());
    }

    @Test
    void sweepMissedRounds_oneChoreFailing_doesNotStopTheRest() {
        when(taskRepository.findUidsWithRoundPast(any(), any(), any(), any()))
                .thenReturn(List.of("tsk-bad", TASK_UID));
        when(taskRepository.findForUpdateByUid("tsk-bad")).thenThrow(new IllegalStateException("boom"));
        locked(recurring(today().minusDays(1), member(7L)));
        transactionsRunInline();

        sweeper.sweepMissedRounds();

        // Each chore commits on its own, so one bad row costs that chore and not the run.
        assertThat(savedCompletion().getOutcome()).isEqualTo(TaskOutcome.MISSED);
    }

    // ------------------------------------------------------------- the round stays recordable

    @Test
    void sweepMissedRounds_weeklyRoundWhoseSuccessorIsNotDueYet_isWrittenOffButKeepsTheAnchor() {
        LocalDate due = today().minusDays(1);
        workListIs(TASK_UID);
        Task task = onCadence(RecurrenceType.WEEKLY, due, member(7L));
        locked(task);

        sweeper.sweepMissedRounds();

        assertThat(savedCompletion().getOutcome()).isEqualTo(TaskOutcome.MISSED);
        // Parked, so the round is still what a completion lands on: rolling to next week would
        // make the chore "not due yet" for six days and lose the work of whoever does it late.
        assertThat(task.getDueDate()).isEqualTo(due);
    }

    @Test
    void sweepMissedRounds_weeklyRoundWhoseSuccessorHasArrived_rollsOnAtLast() {
        workListIs(TASK_UID);
        Task task = onCadence(RecurrenceType.WEEKLY, today().minusDays(7), member(7L));
        locked(task);

        sweeper.sweepMissedRounds();

        assertThat(task.getDueDate()).isEqualTo(today());
    }

    @Test
    void sweepMissedRounds_oneOff_isWrittenOffAndStaysRecordableForGood() {
        workListIs(TASK_UID);
        Task task = onCadence(null, today().minusDays(30), member(7L));
        locked(task);

        sweeper.sweepMissedRounds();

        // It has one round and no next, so the anchor never moves and the chore can still be done.
        assertThat(savedCompletion().getOutcome()).isEqualTo(TaskOutcome.MISSED);
        assertThat(task.getDueDate()).isEqualTo(today().minusDays(30));
    }

    @Test
    void sweepMissedRounds_customRecurrence_isWrittenOffWithoutAskingForANextRound() {
        workListIs(TASK_UID);
        Task task = onCadence(RecurrenceType.CUSTOM, today().minusDays(1), member(7L));
        locked(task);

        sweeper.sweepMissedRounds();

        // RecurrenceSchedule refuses CUSTOM, so asking it for a next round would throw and cost
        // this chore its sweep on every run for ever.
        assertThat(savedCompletion().getOutcome()).isEqualTo(TaskOutcome.MISSED);
        assertThat(task.getDueDate()).isEqualTo(today().minusDays(1));
    }

    // ------------------------------------------------------------------ fixtures

    private void workListIs(String... uids) {
        when(taskRepository.findUidsWithRoundPast(any(), any(), any(), any())).thenReturn(List.of(uids));
        transactionsRunInline();
    }

    // The template is built from the mocked manager, so a begin/commit is a no-op and the callback
    // runs straight through - which is what lets this test the sweep rather than Spring.
    private void transactionsRunInline() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
    }

    private void locked(Task task) {
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.of(task));
    }

    private Task recurring(LocalDate due, GroupMember assignee) {
        return recurring(due, LATE_EVENING, assignee);
    }

    private Task recurring(LocalDate due, LocalTime time, GroupMember assignee) {
        return onCadence(RecurrenceType.DAILY, due, time, assignee);
    }

    private Task onCadence(RecurrenceType type, LocalDate due, GroupMember assignee) {
        return onCadence(type, due, LATE_EVENING, assignee);
    }

    private Task onCadence(RecurrenceType type, LocalDate due, LocalTime time,
                           GroupMember assignee) {
        return Task.builder()
                .idTask(TASK_ID).uid(TASK_UID).name("Bins")
                .status(TaskStatus.TODO)
                .isActive(true)
                .recurrenceType(type)
                .dueDate(due)
                .dueTime(time)
                .assignedTo(assignee)
                .group(Group.builder().idGroup(1L).uid("grp-1").timeZone("UTC").build())
                .build();
    }

    private GroupMember member(Long id) {
        return GroupMember.builder().idGroupMember(id).uid("gm-" + id).build();
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    @Test
    void sweepMissedRounds_choreWithAnOwner_attributesTheMissBeforeHandingItBack() {
        LocalDate due = today().minusDays(1);
        Task task = recurring(due, member(7L));
        task.setDefaultAssignee(member(9L));
        workListIs(TASK_UID);
        locked(task);

        sweeper.sweepMissedRounds();

        // The miss names whoever let the round pass, not whoever comes next: the hand-back clears
        // the very field the row is attributed from, so order is the whole of this.
        assertThat(savedCompletion().getAttributedTo().getIdGroupMember()).isEqualTo(7L);
        assertThat(task.getAssignedTo().getIdGroupMember()).isEqualTo(9L);
    }

    @Test
    void sweepMissedRounds_unownedChore_leavesTheMissedRoundOpenToAnybody() {
        LocalDate due = today().minusDays(1);
        Task task = recurring(due, member(7L));
        workListIs(TASK_UID);
        locked(task);

        sweeper.sweepMissedRounds();

        // A round ending hands the chore back however it ended. Somebody assigned one can shed it
        // by letting it pass, which is the cost of a missed round being a round like any other.
        assertThat(savedCompletion().getAttributedTo().getIdGroupMember()).isEqualTo(7L);
        assertThat(task.getAssignedTo()).isNull();
    }

    private TaskCompletion savedCompletion() {
        ArgumentCaptor<TaskCompletion> saved = ArgumentCaptor.forClass(TaskCompletion.class);
        verify(taskCompletionRepository, atLeastOnce()).save(saved.capture());
        return saved.getValue();
    }
}
