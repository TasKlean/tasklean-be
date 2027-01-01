package com.tasklean.api.domain.taskcompletion;

import com.tasklean.api.common.KeysetCursor;
import com.tasklean.api.common.exception.BusinessRuleException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.auditlog.AuditAction;
import com.tasklean.api.domain.auditlog.AuditChanges;
import com.tasklean.api.domain.auditlog.AuditEntityType;
import com.tasklean.api.domain.auditlog.AuditFieldChange;
import com.tasklean.api.domain.auditlog.AuditLogService;
import com.tasklean.api.domain.group.GroupClock;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.task.TaskNotifications;
import com.tasklean.api.domain.task.RecurrenceSchedule;
import com.tasklean.api.domain.task.RecurrenceType;
import com.tasklean.api.domain.task.TaskAssignmentReset;
import com.tasklean.api.domain.task.Task;
import com.tasklean.api.domain.task.TaskRepository;
import com.tasklean.api.domain.task.TaskStatus;
import com.tasklean.api.domain.taskcompletion.dto.CompleteTaskRequest;
import com.tasklean.api.domain.taskcompletion.dto.SkipTaskRequest;
import com.tasklean.api.domain.taskcompletion.dto.TaskCompletionResponse;
import com.tasklean.api.domain.taskcompletion.dto.TaskHistoryPage;
import com.tasklean.api.domain.taskcompletion.dto.TaskHistoryQueryRequest;
import com.tasklean.api.domain.upload.PhotoUrls;
import com.tasklean.api.domain.upload.UploadService;
import com.tasklean.api.domain.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Limit;
import org.springframework.security.access.AccessDeniedException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Recording what became of one round of a chore. The rules that matter here are who may record it,
 * what stops the same round being recorded twice, and what the schedule does afterwards.
 */
@ExtendWith(MockitoExtension.class)
class TaskCompletionServiceTest {

    @Mock
    private TaskCompletionRepository taskCompletionRepository;
    @Mock
    private TaskRepository taskRepository;
    @Mock
    private GroupMemberRepository groupMemberRepository;
    @Mock
    private RecurrenceSchedule recurrenceSchedule;

    // The real one, like the clock: it is pure logic over the task, and mocking it would leave
    // every assertion about who holds the chore after a round proving nothing.
    @Mock
    private TaskNotifications taskNotifications;

    @Spy
    private TaskAssignmentReset assignmentReset =
            new TaskAssignmentReset(mock(TaskNotifications.class));
    @Mock
    private KeysetCursor keysetCursor;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private UploadService uploadService;

    @Mock
    private PhotoUrls photoUrls;
    @Spy
    private Clock clock = Clock.systemUTC();
    // Real, not mocked: dayOf reads no clock, so the zone arithmetic stays genuine. A test wanting a
    // particular calendar pins today(), a spy's field being replaced after the initializers run.
    @Spy
    private GroupClock groupClock = new GroupClock(Clock.systemUTC());
    @InjectMocks
    private TaskCompletionService taskCompletionService;

    private static final String TASK_UID = "tsk-1";
    private static final Long TASK_ID = 2L;
    private static final Long GROUP_ID = 10L;
    private static final Long CALLER_USER_ID = 7L;
    private static final Long CALLER_MEMBER_ID = 5L;
    private static final Long OWNER_MEMBER_ID = 8L;
    private static final LocalDate DUE = LocalDate.of(2026, 11, 16);
    private static final LocalTime DUE_TIME = LocalTime.of(9, 0);

    private GroupMember member(Long id) {
        return GroupMember.builder().idGroupMember(id).isActive(true)
                .user(User.builder().idUser(CALLER_USER_ID).name("Bob").build())
                .group(Group.builder().idGroup(GROUP_ID).timeZone("UTC").build())
                .build();
    }

    private AuditChanges capturedChanges(AuditAction action) {
        ArgumentCaptor<AuditChanges> changes = ArgumentCaptor.forClass(AuditChanges.class);
        verify(auditLogService).recordEvent(eq(AuditEntityType.TASK), eq(TASK_ID), eq(action),
                any(), any(), changes.capture());
        return changes.getValue();
    }

    private Task task() {
        return Task.builder().idTask(TASK_ID).uid(TASK_UID).name("Clean").status(TaskStatus.TODO)
                .dueDate(DUE).dueTime(DUE_TIME).estimatedTimeMinutes(15)
                .group(Group.builder().idGroup(GROUP_ID).uid("grp-1").timeZone("UTC").build())
                .build();
    }

    // A repeating chore, which is the only kind a round rolls on - and so the only kind handed
    // back when one ends.
    private Task repeating() {
        Task task = task();
        task.setRecurrenceType(RecurrenceType.WEEKLY);
        return task;
    }

    private void locked(Task task) {
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.of(task));
        when(taskRepository.save(any(Task.class))).thenAnswer(i -> i.getArgument(0));
    }

    // The paths that refuse never reach a save, so stubbing one would be an unused stub rather
    // than part of the case.
    private void lockedWithoutSaving(Task task) {
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.of(task));
    }

    // Lenient and class-wide: undoing a round resolves the caller too, so membership is now a
    // precondition of every write path here rather than a fact each test sets up.
    @BeforeEach
    void callerIsMemberOfTheHousehold() {
        lenient().when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.of(member(CALLER_MEMBER_ID)));
    }

    private void callerIsMember() {
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.of(member(CALLER_MEMBER_ID)));
    }

    private void completionSaves() {
        when(taskCompletionRepository.save(any(TaskCompletion.class))).thenAnswer(i -> {
            TaskCompletion tc = i.getArgument(0);
            tc.setIdTaskCompletion(99L);
            return tc;
        });
    }

    private TaskCompletion saved() {
        ArgumentCaptor<TaskCompletion> captor = ArgumentCaptor.forClass(TaskCompletion.class);
        verify(taskCompletionRepository).save(captor.capture());
        return captor.getValue();
    }

    private Task savedTask() {
        ArgumentCaptor<Task> captor = ArgumentCaptor.forClass(Task.class);
        verify(taskRepository).save(captor.capture());
        return captor.getValue();
    }

    private CompleteTaskRequest completeRequest(Integer minutes) {
        CompleteTaskRequest r = new CompleteTaskRequest();
        r.setNote("done");
        r.setMinutes(minutes);
        return r;
    }

    private TaskCompletionResponse complete(Task task) {
        locked(task);
        callerIsMember();
        completionSaves();
        return taskCompletionService.complete(TASK_UID, completeRequest(null), CALLER_USER_ID);
    }

    // ---------------------------------------------------------------- who may record

    @Test
    void complete_choreAssignedToTheCaller_isRecorded() {
        Task task = task();
        task.setAssignedTo(member(CALLER_MEMBER_ID));

        TaskCompletionResponse response = complete(task);

        assertThat(response.getOutcome()).isEqualTo(TaskOutcome.DONE);
        assertThat(saved().getAttributedTo().getIdGroupMember()).isEqualTo(CALLER_MEMBER_ID);
        // The uid is NOT NULL and this is one of the two paths that write a round, so a mocked
        // repository is the only thing between a forgotten uid here and a 500 in production.
        assertThat(saved().getUid()).isNotBlank();
    }

    @Test
    void complete_unassignedOneOff_isClaimedInTheSameCall() {
        Task task = task();

        complete(task);

        // Doing it is what takes it: asking somebody to assign it to themselves first would only
        // ever be answered yes.
        assertThat(savedTask().getAssignedTo().getIdGroupMember()).isEqualTo(CALLER_MEMBER_ID);

        // The same entry TaskService.claimTask writes, named the same way - one action reading as
        // two things is what this guards.
        ArgumentCaptor<AuditChanges> changes = ArgumentCaptor.forClass(AuditChanges.class);
        verify(auditLogService).recordEvent(eq(AuditEntityType.TASK), eq(TASK_ID),
                eq(AuditAction.TASK_CLAIMED), any(), any(), changes.capture());
        assertThat(changes.getValue().fields()).containsExactly("assignedToUid");
    }

    @Test
    void complete_choreAssignedToSomebodyElse_isRefused() {
        Task task = task();
        task.setAssignedTo(member(999L));
        lockedWithoutSaving(task);
        callerIsMember();

        // Not a 404: the caller can see it on the board, so pretending it is not there would be a
        // worse answer than saying it is not theirs.
        assertThatThrownBy(() -> taskCompletionService.complete(TASK_UID, completeRequest(null), CALLER_USER_ID))
                .isInstanceOf(AccessDeniedException.class);
        verify(taskCompletionRepository, never()).save(any());
    }

    @Test
    void complete_callerFromAnotherHousehold_isRefused() {
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.of(task()));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskCompletionService.complete(TASK_UID, completeRequest(null), CALLER_USER_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void complete_memberWhoHasLeft_isRefused() {
        GroupMember former = member(CALLER_MEMBER_ID);
        former.setIsActive(false);
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.of(task()));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.of(former));

        assertThatThrownBy(() -> taskCompletionService.complete(TASK_UID, completeRequest(null), CALLER_USER_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void complete_deletedTask_isNotFound() {
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskCompletionService.complete(TASK_UID, completeRequest(null), CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void complete_always_readsTheTaskWithItsRowLocked() {
        complete(task());

        // The schedule is read and then written forward, so two people finishing the same chore at
        // once must not both read the same due date.
        verify(taskRepository).findForUpdateByUid(TASK_UID);
        verify(taskRepository, never()).findByUidAndIsActiveTrue(any());
    }

    // ---------------------------------------------------------------- what stops a second record

    @Test
    void complete_archivedChore_isRefused() {
        Task task = task();
        task.setStatus(TaskStatus.ARCHIVED);
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.of(task));

        assertThatThrownBy(() -> taskCompletionService.complete(TASK_UID, completeRequest(null), CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void complete_roundAlreadyRecorded_isAConflictRatherThanAConstraintViolation() {
        Task task = task();
        lockedWithoutSaving(task);
        callerIsMember();
        roundHolds(task, TaskOutcome.DONE);

        assertThatThrownBy(() -> taskCompletionService.complete(TASK_UID, completeRequest(null), CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class);
        verify(taskCompletionRepository, never()).save(any());
    }

    @Test
    void complete_roundWrittenOffAsMissed_reusesThatRowRatherThanRefusingIt() {
        Task task = task();
        locked(task);
        callerIsMember();
        completionSaves();
        TaskCompletion miss = roundHolds(task, TaskOutcome.MISSED);

        taskCompletionService.complete(TASK_UID, completeRequest(null), CALLER_USER_ID);

        // uq_tc_task_due allows one live row per round, so a late completion overwrites the miss
        // rather than inserting beside it - the work happened, and it happened on that round.
        ArgumentCaptor<TaskCompletion> saved = ArgumentCaptor.forClass(TaskCompletion.class);
        verify(taskCompletionRepository).save(saved.capture());
        assertThat(saved.getValue()).isSameAs(miss);
        assertThat(miss.getOutcome()).isEqualTo(TaskOutcome.DONE);
        assertThat(miss.getDueDate()).isEqualTo(DUE);
        assertThat(miss.getMinutes()).isEqualTo(15);
        assertThat(miss.getAttributedTo().getIdGroupMember()).isEqualTo(CALLER_MEMBER_ID);
    }

    @Test
    void skip_roundWrittenOffAsMissed_reusesThatRowToo() {
        Task task = task();
        locked(task);
        callerIsMember();
        completionSaves();
        TaskCompletion miss = roundHolds(task, TaskOutcome.MISSED);

        taskCompletionService.skip(TASK_UID, new SkipTaskRequest(), CALLER_USER_ID);

        // "I am not doing yesterday's" is as valid an answer as doing it, and takes the same slot.
        assertThat(miss.getOutcome()).isEqualTo(TaskOutcome.SKIPPED);
        assertThat(miss.getMinutes()).isNull();
    }

    // The one live row standing against this round, as the sweep or an earlier caller left it.
    private TaskCompletion roundHolds(Task task, TaskOutcome outcome) {
        TaskCompletion existing = TaskCompletion.builder().task(task)
                .idTaskCompletion(7L).dueDate(DUE).outcome(outcome).isActive(true).build();
        when(taskCompletionRepository.findByTaskIdTaskAndDueDateAndIsActiveTrue(TASK_ID, DUE))
                .thenReturn(Optional.of(existing));
        return existing;
    }

    @Test
    void complete_undatedOneOffAlreadyDone_isRefusedOnItsStatus() {
        Task task = task();
        task.setDueDate(null);
        task.setStatus(TaskStatus.COMPLETED);
        lockedWithoutSaving(task);
        callerIsMember();

        // A one-off with no due date has no instance key to collide on, so its status is the only
        // thing standing between it and a second completion.
        assertThatThrownBy(() -> taskCompletionService.complete(TASK_UID, completeRequest(null), CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class);
        verify(taskCompletionRepository, never()).existsByTaskIdTaskAndDueDateAndIsActiveTrue(any(), any());
    }

    // ---------------------------------------------------------------- what the schedule does

    @Test
    void complete_recurringChore_rollsForwardFromTheDueDateAndStaysOpen() {
        Task task = task();
        task.setRecurrenceType(RecurrenceType.WEEKLY);
        LocalDate nextWeek = DUE.plusWeeks(1);
        when(recurrenceSchedule.rollForward(eq(RecurrenceType.WEEKLY), any(), eq(DUE), any()))
                .thenReturn(nextWeek);

        TaskCompletionResponse response = complete(task);

        // Counted from the due date, not from now, so a weekly Monday chore done on Thursday is
        // next due the following Monday.
        assertThat(savedTask().getDueDate()).isEqualTo(nextWeek);
        assertThat(savedTask().getStatus()).isEqualTo(TaskStatus.TODO);
        assertThat(response.getTaskDueDate()).isEqualTo(nextWeek);
    }

    @Test
    void complete_always_namesTheRoundOnTheTrail() {
        complete(task());

        // The entry no longer carries the completion's id, and its own timestamp cannot stand in:
        // a chore is recordable early and late, so the two differ exactly when it matters.
        assertThat(capturedChanges(AuditAction.COMPLETE).entries())
                .containsExactly(AuditFieldChange.shown("dueDate", null, DUE));
    }

    @Test
    void complete_undatedOneOff_stillRecordsTheEntryWithNoRound() {
        Task undated = task();
        undated.setDueDate(null);

        complete(undated);

        // There is no round to name, and an empty set of changes writes no entry at all - so this
        // must pass none rather than an empty one, or a one-off would audit as nothing.
        verify(auditLogService).recordEvent(eq(AuditEntityType.TASK), eq(TASK_ID),
                eq(AuditAction.COMPLETE), any(), any(), isNull());
    }

    @Test
    void complete_oneOffChore_isFinishedRatherThanRescheduled() {
        TaskCompletionResponse response = complete(task());

        assertThat(savedTask().getStatus()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(savedTask().getDateCompleted()).isNotNull();
        assertThat(response.getTaskStatus()).isEqualTo(TaskStatus.COMPLETED);
        verify(recurrenceSchedule, never()).rollForward(any(), any(), any(), any());
    }

    @Test
    void complete_always_recordsTheRoundThatWasDueRatherThanTheMomentItWasDone() {
        complete(task());

        // The due date is what identifies the round; when it was finished is a separate fact.
        assertThat(saved().getDueDate()).isEqualTo(DUE);
        assertThat(saved().getDateCompleted()).isNotNull();
    }

    // ---------------------------------------------------------------- minutes

    @Test
    void complete_noMinutesReported_snapshotsTheEstimate() {
        complete(task());

        // Snapshotted so a later edit to the estimate cannot rewrite what the share said last month.
        assertThat(saved().getMinutes()).isEqualTo(15);
    }

    @Test
    void complete_minutesReported_keepsWhatWasReported() {
        Task task = task();
        locked(task);
        callerIsMember();
        completionSaves();

        taskCompletionService.complete(TASK_UID, completeRequest(40), CALLER_USER_ID);

        assertThat(saved().getMinutes()).isEqualTo(40);
    }

    @Test
    void complete_noMinutesAndNoEstimate_leavesThemUnknown() {
        Task task = task();
        task.setEstimatedTimeMinutes(null);

        complete(task);

        assertThat(saved().getMinutes()).isNull();
    }

    // ---------------------------------------------------------------- skipping

    @Test
    void skip_always_recordsTheRoundAsSkippedAndStillMovesOn() {
        Task task = task();
        task.setAssignedTo(member(CALLER_MEMBER_ID));
        task.setRecurrenceType(RecurrenceType.DAILY);
        locked(task);
        callerIsMember();
        completionSaves();
        when(recurrenceSchedule.rollForward(any(), any(), eq(DUE), any())).thenReturn(DUE.plusDays(1));

        SkipTaskRequest request = new SkipTaskRequest();
        request.setNote("away this week");
        taskCompletionService.skip(TASK_UID, request, CALLER_USER_ID);

        // A skipped round happened and nobody did it, which is a different fact from it never
        // having come round - so the schedule moves on exactly as it does for a done one.
        assertThat(saved().getOutcome()).isEqualTo(TaskOutcome.SKIPPED);
        assertThat(savedTask().getDueDate()).isEqualTo(DUE.plusDays(1));
        // On the chore, not on the row the skip wrote: a round has no CREATE entry of its own,
        // so on its own id it would be invisible to every member but the one who skipped it.
        verify(auditLogService).recordEvent(eq(AuditEntityType.TASK), eq(TASK_ID),
                eq(AuditAction.TASK_SKIPPED), any(), any(), any());
        assertThat(capturedChanges(AuditAction.TASK_SKIPPED).entries())
                .containsExactly(AuditFieldChange.shown("dueDate", null, DUE));
    }

    @Test
    void skip_always_recordsNoMinutesEvenWhenTheChoreIsEstimated() {
        Task task = task();
        task.setAssignedTo(member(CALLER_MEMBER_ID));

        locked(task);
        callerIsMember();
        completionSaves();
        taskCompletionService.skip(TASK_UID, new SkipTaskRequest(), CALLER_USER_ID);

        // Nobody spent that time, and the share must not read as though they had - which is what
        // snapshotting the estimate on every outcome alike would have done.
        assertThat(saved().getMinutes()).isNull();
    }

    // ---------------------------------------------------------------- history

    @Test
    void getHistory_moreInstancesThanThePageHolds_handsOutACursor() {
        when(taskRepository.findByUidAndIsActiveTrue(TASK_UID)).thenReturn(Optional.of(task()));
        when(taskCompletionRepository.findHistory(eq(TASK_ID), any(Limit.class)))
                .thenReturn(List.of(entry(1L, DUE), entry(2L, DUE.minusDays(1))));
        when(keysetCursor.encode(any(), anyString())).thenReturn("next");

        TaskHistoryPage page = taskCompletionService.getHistory(TASK_UID, query(null, 1));

        // One row more than the page holds is read, so a cursor means a further instance really
        // exists rather than being handed out on every page including the last.
        assertThat(page.getItems()).hasSize(1);
        assertThat(page.getNextCursor()).isEqualTo("next");
    }

    @Test
    void getHistory_aPageOfRounds_signsEveryProofPictureInOneLookup() {
        when(taskRepository.findByUidAndIsActiveTrue(TASK_UID)).thenReturn(Optional.of(task()));
        TaskCompletion withProof = entry(1L, DUE);
        withProof.setCompletionPhotoUid("upl-1");
        when(taskCompletionRepository.findHistory(eq(TASK_ID), any(Limit.class)))
                .thenReturn(List.of(withProof));
        when(photoUrls.signedUrls(List.of("upl-1"), GROUP_ID))
                .thenReturn(Map.of("upl-1", "https://proof"));

        TaskHistoryPage page = taskCompletionService.getHistory(TASK_UID, query(null, 20));

        // Signed for the chore's own household, which the read already proved membership of.
        assertThat(page.getItems().getFirst().getPhotoSignedUrl()).isEqualTo("https://proof");
    }

    @Test
    void getHistory_aRoundWithNoProof_carriesNoSignedUrl() {
        when(taskRepository.findByUidAndIsActiveTrue(TASK_UID)).thenReturn(Optional.of(task()));
        when(taskCompletionRepository.findHistory(eq(TASK_ID), any(Limit.class)))
                .thenReturn(List.of(entry(1L, DUE)));

        TaskHistoryPage page = taskCompletionService.getHistory(TASK_UID, query(null, 20));

        assertThat(page.getItems().getFirst().getPhotoSignedUrl()).isNull();
    }

    @Test
    void getHistory_lastPage_handsOutNoCursor() {
        when(taskRepository.findByUidAndIsActiveTrue(TASK_UID)).thenReturn(Optional.of(task()));
        when(taskCompletionRepository.findHistory(eq(TASK_ID), any(Limit.class)))
                .thenReturn(List.of(entry(1L, DUE)));

        TaskHistoryPage page = taskCompletionService.getHistory(TASK_UID, query(null, 20));

        assertThat(page.getItems()).hasSize(1);
        assertThat(page.getNextCursor()).isNull();
    }

    @Test
    void getHistory_aCursor_resumesAfterThatPosition() {
        when(taskRepository.findByUidAndIsActiveTrue(TASK_UID)).thenReturn(Optional.of(task()));
        LocalDateTime finishedAt = DUE.atTime(DUE_TIME);
        when(keysetCursor.decode("page-2"))
                .thenReturn(new KeysetCursor.Position(finishedAt, entryUid(9L)));
        when(taskCompletionRepository.findHistoryAfter(
                eq(TASK_ID), eq(finishedAt), eq(entryUid(9L)), any(Limit.class)))
                .thenReturn(List.of());

        taskCompletionService.getHistory(TASK_UID, query("page-2", 20));

        // A separate finder, not a null guard in the query: Postgres cannot infer a bare
        // parameter's type inside an "is null" test and refuses the statement.
        verify(taskCompletionRepository).findHistoryAfter(
                eq(TASK_ID), eq(finishedAt), eq(entryUid(9L)), any(Limit.class));
        verify(taskCompletionRepository, never()).findHistory(any(), any(Limit.class));
    }

    @Test
    void getHistory_always_pagesOnWhenTheRoundWasRecordedRatherThanWhenItWasDue() {
        when(taskRepository.findByUidAndIsActiveTrue(TASK_UID)).thenReturn(Optional.of(task()));
        TaskCompletion first = entry(1L, DUE);
        when(taskCompletionRepository.findHistory(eq(TASK_ID), any(Limit.class)))
                .thenReturn(List.of(first, entry(2L, null)));
        when(keysetCursor.encode(any(), anyString())).thenReturn("next");

        taskCompletionService.getHistory(TASK_UID, query(null, 1));

        // The due date is nullable, and comparing a null one yields unknown - so a cursor built on
        // it would skip every instance of an undated chore, silently, with the page before it
        // reporting no next page at all.
        verify(keysetCursor).encode(first.getDateCompleted(), first.getUid());
    }

    @Test
    void getHistory_deletedTask_isNotFound() {
        when(taskRepository.findByUidAndIsActiveTrue(TASK_UID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskCompletionService.getHistory(TASK_UID, query(null, 20)))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ---------------------------------------------------------------- who holds it next

    @Test
    void complete_unassignedRepeatingChore_isNotClaimedByTheDoer() {
        Task task = repeating();

        complete(task);

        // Recording a round credits a person, it does not hand them the chore. Claimed here, a
        // shared chore would quietly become whoever got to it first.
        assertThat(savedTask().getAssignedTo()).isNull();
        assertThat(saved().getAttributedTo().getIdGroupMember()).isEqualTo(CALLER_MEMBER_ID);
        verify(auditLogService, never()).recordEvent(any(), any(), eq(AuditAction.TASK_CLAIMED),
                any(), any(), any());
    }

    @Test
    void complete_repeatingChoreCoveredForTheOwner_handsItBackToThem() {
        Task task = repeating();
        task.setDefaultAssignee(member(OWNER_MEMBER_ID));
        task.setAssignedTo(member(CALLER_MEMBER_ID));

        complete(task);

        // Cover for one round, not a handover: the owner has it again for the next.
        assertThat(savedTask().getAssignedTo().getIdGroupMember()).isEqualTo(OWNER_MEMBER_ID);
        ArgumentCaptor<AuditChanges> changes = ArgumentCaptor.forClass(AuditChanges.class);
        verify(auditLogService).recordEvent(eq(AuditEntityType.TASK), eq(TASK_ID),
                eq(AuditAction.TASK_ASSIGNED), any(), any(), changes.capture());
        assertThat(changes.getValue().fields()).containsExactly("assignedToUid");
    }

    @Test
    void complete_repeatingChoreTheOwnerDidThemselves_recordsNoHandBack() {
        Task task = repeating();
        task.setDefaultAssignee(member(CALLER_MEMBER_ID));
        task.setAssignedTo(member(CALLER_MEMBER_ID));

        complete(task);

        // It never changed hands, so nothing happened to record. An entry per round would file
        // the same sentence for ever on a trail that is never pruned.
        assertThat(savedTask().getAssignedTo().getIdGroupMember()).isEqualTo(CALLER_MEMBER_ID);
        verify(auditLogService, never()).recordEvent(any(), any(), eq(AuditAction.TASK_ASSIGNED),
                any(), any(), any());
    }

    // ---------------------------------------------------------------- undo

    @Test
    void undo_theNewestEntry_putsTheScheduleBackWhereItWas() {
        TaskCompletion entry = entry(99L, DUE);
        Task task = task();
        task.setStatus(TaskStatus.COMPLETED);
        task.setDueDate(DUE.plusWeeks(1));
        when(taskCompletionRepository.findDetailedByUid(entryUid(99L))).thenReturn(Optional.of(entry));
        locked(task);
        when(taskCompletionRepository.findLatestByTask(TASK_ID)).thenReturn(Optional.of(entry));
        when(taskCompletionRepository.save(entry)).thenReturn(entry);

        TaskCompletionResponse response = taskCompletionService.undo(entryUid(99L), CALLER_USER_ID);

        // The stored due date is what makes this exact rather than a guess.
        assertThat(entry.getIsActive()).isFalse();
        assertThat(savedTask().getDueDate()).isEqualTo(DUE);
        assertThat(savedTask().getStatus()).isEqualTo(TaskStatus.TODO);
        assertThat(response.getTaskStatus()).isEqualTo(TaskStatus.TODO);
        // The round taken back, which the entry's own timestamp cannot say: an undo happens
        // whenever somebody notices, not on the day the round was for.
        assertThat(capturedChanges(AuditAction.COMPLETION_UNDONE).entries())
                .containsExactly(AuditFieldChange.shown("dueDate", null, DUE));
    }

    @Test
    void undo_repeatingChore_handsItBackToTheOwnerNotTheDoer() {
        TaskCompletion entry = entry(99L, DUE);
        Task task = repeating();
        task.setDefaultAssignee(member(OWNER_MEMBER_ID));
        task.setAssignedTo(member(CALLER_MEMBER_ID));
        when(taskCompletionRepository.findDetailedByUid(entryUid(99L))).thenReturn(Optional.of(entry));
        locked(task);
        when(taskCompletionRepository.findLatestByTask(TASK_ID)).thenReturn(Optional.of(entry));
        when(taskCompletionRepository.save(entry)).thenReturn(entry);

        taskCompletionService.undo(entryUid(99L), CALLER_USER_ID);

        // Undo restores the schedule, not the assignment: the record cannot tell a round somebody
        // was given from one they picked up, so the chore goes back to whose it is.
        assertThat(savedTask().getAssignedTo().getIdGroupMember()).isEqualTo(OWNER_MEMBER_ID);
    }

    @Test
    void undo_repeatingChoreHandedBack_recordsItAsARoundEndingDoes() {
        TaskCompletion entry = entry(99L, DUE);
        Task task = repeating();
        task.setDefaultAssignee(member(OWNER_MEMBER_ID));
        task.setAssignedTo(member(CALLER_MEMBER_ID));
        when(taskCompletionRepository.findDetailedByUid(entryUid(99L))).thenReturn(Optional.of(entry));
        locked(task);
        when(taskCompletionRepository.findLatestByTask(TASK_ID)).thenReturn(Optional.of(entry));
        when(taskCompletionRepository.save(entry)).thenReturn(entry);

        taskCompletionService.undo(entryUid(99L), CALLER_USER_ID);

        // The chore changed hands here exactly as it does when a round is recorded, so the trail
        // must say so down this path too - undoing a cover is not a silent reassignment.
        ArgumentCaptor<AuditChanges> changes = ArgumentCaptor.forClass(AuditChanges.class);
        verify(auditLogService).recordEvent(eq(AuditEntityType.TASK), eq(TASK_ID),
                eq(AuditAction.TASK_ASSIGNED), any(), any(), changes.capture());
        assertThat(changes.getValue().fields()).containsExactly("assignedToUid");
    }

    @Test
    void undo_anOlderEntry_isRefused() {
        TaskCompletion older = entry(50L, DUE.minusWeeks(1));
        when(taskCompletionRepository.findDetailedByUid(entryUid(50L))).thenReturn(Optional.of(older));
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.of(task()));
        when(taskCompletionRepository.findLatestByTask(TASK_ID)).thenReturn(Optional.of(entry(99L, DUE)));

        // Putting the anchor back to an earlier round would leave the schedule behind rounds that
        // already happened.
        assertThatThrownBy(() -> taskCompletionService.undo(entryUid(50L), CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class);
        verify(taskRepository, never()).save(any());
    }

    @Test
    void undo_archivedChore_isRefused() {
        TaskCompletion entry = entry(99L, DUE);
        when(taskCompletionRepository.findDetailedByUid(entryUid(99L))).thenReturn(Optional.of(entry));
        Task archived = task();
        archived.setStatus(TaskStatus.ARCHIVED);
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.of(archived));

        // An undo puts the chore back to TODO, so it would quietly bring a retired one back onto
        // every board. Refused before the newest-entry check, so nothing is written either way.
        assertThatThrownBy(() -> taskCompletionService.undo(entryUid(99L), CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class);
        verify(taskRepository, never()).save(any());
        verify(taskCompletionRepository, never()).save(any());
    }

    @Test
    void undo_always_locksTheTaskBeforeCheckingWhichEntryIsNewest() {
        TaskCompletion entry = entry(99L, DUE);
        when(taskCompletionRepository.findDetailedByUid(entryUid(99L))).thenReturn(Optional.of(entry));
        locked(task());
        when(taskCompletionRepository.findLatestByTask(TASK_ID)).thenReturn(Optional.of(entry));
        when(taskCompletionRepository.save(entry)).thenReturn(entry);

        taskCompletionService.undo(entryUid(99L), CALLER_USER_ID);

        // A completion landing in between would otherwise make this one the second-newest and move
        // the anchor backwards past it.
        verify(taskRepository).findForUpdateByUid(TASK_UID);
    }

    @Test
    void undo_entryAlreadyUndone_isNotFound() {
        TaskCompletion entry = entry(99L, DUE);
        entry.setIsActive(false);
        when(taskCompletionRepository.findDetailedByUid(entryUid(99L))).thenReturn(Optional.of(entry));

        assertThatThrownBy(() -> taskCompletionService.undo(entryUid(99L), CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getCompletion_undoneEntry_isNotFound() {
        TaskCompletion entry = entry(99L, DUE);
        entry.setIsActive(false);
        when(taskCompletionRepository.findDetailedByUid(entryUid(99L))).thenReturn(Optional.of(entry));

        assertThatThrownBy(() -> taskCompletionService.getCompletion(entryUid(99L)))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getCompletion_found_namesItselfAndItsTaskByUidRatherThanId() {
        when(taskCompletionRepository.findDetailedByUid(entryUid(99L)))
                .thenReturn(Optional.of(entry(99L, DUE)));

        TaskCompletionResponse response = taskCompletionService.getCompletion(entryUid(99L));

        assertThat(response.getUid()).isEqualTo(entryUid(99L));
        assertThat(response.getTaskUid()).isEqualTo(TASK_UID);
        assertThat(response.getDueDate()).isEqualTo(DUE);
    }

    private static String entryUid(long id) {
        return "tc-uid-" + id;
    }

    private TaskCompletion entry(Long id, LocalDate dueDate) {
        return TaskCompletion.builder().idTaskCompletion(id).uid(entryUid(id)).task(task()).dueDate(dueDate)
                .outcome(TaskOutcome.DONE).isActive(true)
                .attributedTo(member(CALLER_MEMBER_ID))
                .dateCompleted(LocalDateTime.now(ZoneOffset.UTC))
                .build();
    }

    private TaskHistoryQueryRequest query(String cursor, int limit) {
        TaskHistoryQueryRequest q = new TaskHistoryQueryRequest();
        q.setCursor(cursor);
        q.setLimit(limit);
        return q;
    }

    @Test
    void complete_roundNotDueYet_isRecordedAgainstThatRound() {
        Task ahead = repeating();
        LocalDate due = LocalDate.now(ZoneOffset.UTC).plusDays(3);
        ahead.setDueDate(due);
        locked(ahead);
        callerIsMember();
        completionSaves();
        when(recurrenceSchedule.rollForward(any(), any(), any(), any())).thenReturn(due.plusWeeks(1));

        taskCompletionService.complete(TASK_UID, new CompleteTaskRequest(), CALLER_USER_ID);

        // Doing a chore before it is due is still work that happened, and it is recorded against
        // the round it was for - the roll counts from there, so the schedule does not slide.
        assertThat(saved().getDueDate()).isEqualTo(due);
        verify(recurrenceSchedule).rollForward(any(), any(), eq(due), any());
    }

    @Test
    void complete_theGroupsOwnDay_isRecordedWithoutLookingForAnEarlierRound() {
        // A due date is the day somebody picked on the group's own clock, so the stored value is
        // already the answer to "which day is this round for" - there is no reading of it that
        // could land on another day and make today's round look like a second tap.
        doReturn(LocalDate.parse("2026-11-25")).when(groupClock).today(any());
        Task task = repeating();
        task.getGroup().setTimeZone("America/New_York");
        task.setDueDate(LocalDate.parse("2026-11-25"));
        locked(task);
        callerIsMember();
        completionSaves();

        taskCompletionService.complete(TASK_UID, new CompleteTaskRequest(), CALLER_USER_ID);

        assertThat(saved().getOutcome()).isEqualTo(TaskOutcome.DONE);
        // The round is due today where the group is, so the guard returns before the
        // early-completion branch.
        verify(taskCompletionRepository, never()).findLatestByTask(TASK_ID);
    }

    @Test
    void complete_aRoundThatIsTomorrowWhereTheGroupIs_isStillRefused() {
        // The cap holds on the group's calendar: tomorrow's round with today's already recorded is
        // one tap too many, whatever zone the server happens to be in.
        doReturn(LocalDate.parse("2026-11-24")).when(groupClock).today(any());
        Task task = repeating();
        task.getGroup().setTimeZone("America/New_York");
        task.setDueDate(LocalDate.parse("2026-11-25"));
        lockedWithoutSaving(task);
        callerIsMember();
        when(taskCompletionRepository.findLatestByTask(TASK_ID))
                .thenReturn(Optional.of(entry(99L, LocalDate.parse("2026-11-24"))));

        assertThatThrownBy(() -> taskCompletionService.complete(
                TASK_UID, new CompleteTaskRequest(), CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("ahead of schedule");

        verify(taskCompletionRepository, never()).save(any(TaskCompletion.class));
    }

    @Test
    void complete_whenARoundWasAlreadyDoneAhead_isRefused() {
        Task ahead = repeating();
        ahead.setDueDate(LocalDate.now(ZoneOffset.UTC).plusDays(10));
        lockedWithoutSaving(ahead);
        callerIsMember();
        // The round the tap before this one recorded, still ahead of today.
        when(taskCompletionRepository.findLatestByTask(TASK_ID))
                .thenReturn(Optional.of(entry(99L, LocalDate.now(ZoneOffset.UTC).plusDays(3))));

        assertThatThrownBy(() -> taskCompletionService.complete(TASK_UID, new CompleteTaskRequest(), CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("ahead of schedule");

        // One round ahead is the cap, and it is what closes the double tap now that a round can be
        // recorded early at all: the first tap leaves an entry for a round nobody has reached.
        verify(taskCompletionRepository, never()).save(any(TaskCompletion.class));
    }

    @Test
    void complete_whenTheRoundDoneAheadHasItselfPassed_isAllowedEarlyAgain() {
        Task ahead = repeating();
        LocalDate due = LocalDate.now(ZoneOffset.UTC).plusDays(3);
        ahead.setDueDate(due);
        locked(ahead);
        callerIsMember();
        completionSaves();
        when(taskCompletionRepository.findLatestByTask(TASK_ID))
                .thenReturn(Optional.of(entry(99L, LocalDate.now(ZoneOffset.UTC).minusDays(4))));
        when(recurrenceSchedule.rollForward(any(), any(), any(), any())).thenReturn(due.plusWeeks(1));

        taskCompletionService.complete(TASK_UID, new CompleteTaskRequest(), CALLER_USER_ID);

        // The cap lifts as soon as the round it allowed has come and gone, so a chore done early
        // every week is not stuck after the first one.
        assertThat(saved().getOutcome()).isEqualTo(TaskOutcome.DONE);
    }

    @Test
    void complete_roundDueLaterTheSameDay_isAllowed() {
        Task ahead = task();
        ahead.setDueDate(LocalDate.now(ZoneOffset.UTC));
        ahead.setDueTime(LocalTime.of(23, 30));
        ahead.setRecurrenceType(RecurrenceType.WEEKLY);
        locked(ahead);
        callerIsMember();
        completionSaves();
        when(recurrenceSchedule.rollForward(any(), any(), any(), any()))
                .thenReturn(LocalDate.now(ZoneOffset.UTC).plusDays(7));

        taskCompletionService.complete(TASK_UID, new CompleteTaskRequest(), CALLER_USER_ID);

        // Compared by date, not by instant: a task is there to be done on its day, so one due at
        // 15:00 has to be tickable that morning rather than only from 15:00.
        assertThat(saved().getOutcome()).isEqualTo(TaskOutcome.DONE);
    }

    @Test
    void skip_roundNotDueYet_isRefused() {
        Task ahead = task();
        ahead.setDueDate(LocalDate.now(ZoneOffset.UTC).plusDays(3));
        lockedWithoutSaving(ahead);
        callerIsMember();

        // Skipping says a round went by and nobody did it, which cannot be true of one still
        // ahead - so unlike a completion, a skip is not allowed early.
        assertThatThrownBy(() -> taskCompletionService.skip(TASK_UID, new SkipTaskRequest(), CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("not due yet");
    }
    @Test
    void complete_choreNeedingProofWithNoPhoto_isRefused() {
        Task needsProof = task();
        needsProof.setRequiresPhotoProof(true);
        lockedWithoutSaving(needsProof);
        callerIsMember();

        assertThatThrownBy(() ->
                taskCompletionService.complete(TASK_UID, completeRequest(null), CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("needs a photo");
        verify(taskCompletionRepository, never()).save(any());
    }

    @Test
    void complete_choreNeedingProofWithAPhoto_isRecorded() {
        Task needsProof = task();
        needsProof.setRequiresPhotoProof(true);
        locked(needsProof);
        callerIsMember();
        completionSaves();
        CompleteTaskRequest request = completeRequest(null);
        request.setPhotoUid("upl-1");
        when(uploadService.attachCompletionPhoto("upl-1", needsProof, CALLER_USER_ID))
                .thenReturn("upl-1");

        taskCompletionService.complete(TASK_UID, request, CALLER_USER_ID);

        assertThat(saved().getCompletionPhotoUid()).isEqualTo("upl-1");
    }

    @Test
    void skip_choreNeedingProof_isAllowedWithoutOne() {
        Task needsProof = task();
        needsProof.setRequiresPhotoProof(true);
        locked(needsProof);
        callerIsMember();
        completionSaves();

        taskCompletionService.skip(TASK_UID, new SkipTaskRequest(), CALLER_USER_ID);

        // A skip asserts the work did not happen, so demanding a picture of it is incoherent.
        assertThat(saved().getOutcome()).isEqualTo(TaskOutcome.SKIPPED);
    }

    @Test
    void undo_always_releasesTheProofBehindTheRound() {
        TaskCompletion newest = entry(7L, DUE);
        newest.setCompletionPhotoUid("upl-1");
        when(taskCompletionRepository.findDetailedByUid(entryUid(7L)))
                .thenReturn(Optional.of(newest));
        when(taskRepository.findForUpdateByUid(TASK_UID)).thenReturn(Optional.of(task()));
        when(taskRepository.save(any(Task.class))).thenAnswer(i -> i.getArgument(0));
        when(taskCompletionRepository.findLatestByTask(TASK_ID)).thenReturn(Optional.of(newest));

        taskCompletionService.undo(entryUid(7L), CALLER_USER_ID);

        // An undone round is unreachable, so its proof must not stay a paid-for object.
        verify(uploadService).releaseCompletionPhoto("upl-1");
    }
}
