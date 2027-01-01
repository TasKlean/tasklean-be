package com.tasklean.api.domain.task;

import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import com.tasklean.api.domain.taskcompletion.TaskCompletion;
import com.tasklean.api.domain.taskcompletion.TaskCompletionRepository;
import com.tasklean.api.domain.taskcompletion.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TaskTimeZoneShiftTest {

    // In November Ljubljana is an hour ahead of UTC and New York five behind, so a correction
    // between them moves every reading six hours earlier while the moment itself stays put.
    private static final String LJUBLJANA = "Europe/Ljubljana";
    private static final String NEW_YORK = "America/New_York";
    private static final LocalDate DAY = LocalDate.parse("2026-11-28");
    private static final LocalDate DAY_BEFORE = LocalDate.parse("2026-11-27");

    @Mock
    private TaskRepository taskRepository;
    @Mock
    private TaskCompletionRepository taskCompletionRepository;
    // Real: zoneOf reads no clock, and refusing a group carrying none is its own guard.
    @Spy
    private GroupClock groupClock = new GroupClock(Clock.systemUTC());
    @InjectMocks
    private TaskTimeZoneShift shift;

    @Captor
    private ArgumentCaptor<Collection<LocalDate>> days;

    @Test
    void keepMoments_taskDueInTheOldZone_keepsTheMomentItFellAt() {
        Task task = task(1L, DAY, LocalTime.of(15, 0));
        datedOpen(task);
        roundsAt();

        int moved = shift.keepMoments(group(NEW_YORK), LJUBLJANA);

        assertThat(moved).isEqualTo(1);
        assertThat(task.getDueDate()).isEqualTo(DAY);
        assertThat(task.getDueTime()).isEqualTo(LocalTime.of(9, 0));
    }

    @Test
    void keepMoments_theDayMovesWithIt_takesTheParkedRoundAlong() {
        // 02:00 in Ljubljana is the previous evening in New York, so the day moves too.
        Task task = task(1L, DAY, LocalTime.of(2, 0));
        TaskCompletion parked = round(task, DAY, TaskOutcome.MISSED);
        datedOpen(task);
        roundsAt(parked);

        shift.keepMoments(group(NEW_YORK), LJUBLJANA);

        assertThat(task.getDueDate()).isEqualTo(DAY_BEFORE);
        assertThat(task.getDueTime()).isEqualTo(LocalTime.of(20, 0));
        // Left behind, the sweep would write the same round off a second time and a late completion
        // would make a duplicate instead of reusing this row.
        assertThat(parked.getDueDate()).isEqualTo(DAY_BEFORE);
        verify(taskCompletionRepository).saveAll(List.of(parked));
    }

    @Test
    void keepMoments_theTimeAloneMoves_leavesTheRoundWhereItIs() {
        // A round is filed by its day, so a task whose hour alone changed leaves its round exactly
        // where it belongs - there is nothing to move and nothing it could collide with.
        Task task = task(1L, DAY, LocalTime.of(15, 0));
        TaskCompletion parked = round(task, DAY, TaskOutcome.MISSED);
        datedOpen(task);
        roundsAt(parked);

        shift.keepMoments(group(NEW_YORK), LJUBLJANA);

        assertThat(parked.getDueDate()).isEqualTo(DAY);
        verify(taskCompletionRepository).saveAll(List.of());
    }

    @Test
    void keepMoments_destinationDayAlreadyRecorded_leavesTheTaskAlone() {
        Task task = task(1L, DAY, LocalTime.of(2, 0));
        datedOpen(task);
        roundsAt(round(task, DAY_BEFORE, TaskOutcome.DONE));

        int moved = shift.keepMoments(group(NEW_YORK), LJUBLJANA);

        // Moving onto it would park the anchor on a round the recording guard refuses and the sweep
        // skips, leaving a task nothing can resolve.
        assertThat(moved).isZero();
        assertThat(task.getDueDate()).isEqualTo(DAY);
        assertThat(task.getDueTime()).isEqualTo(LocalTime.of(2, 0));
    }

    @Test
    void keepMoments_zonesSharingAnOffset_movesNothing() {
        Task task = task(1L, DAY, LocalTime.of(15, 0));
        datedOpen(task);
        roundsAt();

        // Paris keeps Ljubljana's offset all year, so the zone really did change and the stored
        // reading still should not.
        int moved = shift.keepMoments(group("Europe/Paris"), LJUBLJANA);

        assertThat(moved).isZero();
        assertThat(task.getDueTime()).isEqualTo(LocalTime.of(15, 0));
    }

    @Test
    void keepMoments_aTaskWithNoTimeOfDay_isLeftAlone() {
        // "Sometime that day" is a day rather than an instant, so there is no moment for a zone to
        // move and the day it names is the same wherever it is read.
        Task task = task(1L, DAY, null);
        datedOpen(task);

        int moved = shift.keepMoments(group(NEW_YORK), LJUBLJANA);

        assertThat(moved).isZero();
        assertThat(task.getDueDate()).isEqualTo(DAY);
        verify(taskCompletionRepository, never()).findActiveRoundsAt(any(), any());
    }

    @Test
    void keepMoments_always_asksOnlyForTheAnchorsAndTheirDestinations() {
        datedOpen(task(1L, DAY, LocalTime.of(2, 0)));
        roundsAt();

        shift.keepMoments(group(NEW_YORK), LJUBLJANA);

        // Finished rounds are history and must not be read, let alone moved.
        verify(taskCompletionRepository).findActiveRoundsAt(anyList(), days.capture());
        assertThat(days.getValue()).containsExactlyInAnyOrder(DAY, DAY_BEFORE);
    }

    @Test
    void keepMoments_noDatedOpenTasks_readsNoRounds() {
        when(taskRepository.findDatedOpenInGroup(1L, TaskStatus.OPEN)).thenReturn(List.of());

        int moved = shift.keepMoments(group(NEW_YORK), LJUBLJANA);

        // An empty id list would be a malformed `in` clause, not an empty result.
        assertThat(moved).isZero();
        verify(taskCompletionRepository, never()).findActiveRoundsAt(any(), any());
    }

    private void datedOpen(Task... tasks) {
        when(taskRepository.findDatedOpenInGroup(1L, TaskStatus.OPEN)).thenReturn(List.of(tasks));
    }

    private void roundsAt(TaskCompletion... rounds) {
        when(taskCompletionRepository.findActiveRoundsAt(anyList(), any()))
                .thenReturn(List.of(rounds));
    }

    private static Task task(long id, LocalDate day, LocalTime time) {
        return Task.builder().idTask(id).uid("task-" + id)
                .status(TaskStatus.TODO).dueDate(day).dueTime(time).build();
    }

    private static TaskCompletion round(Task task, LocalDate due, TaskOutcome outcome) {
        return TaskCompletion.builder().idTaskCompletion(50L + due.getDayOfMonth())
                .task(task).dueDate(due).outcome(outcome).isActive(true).build();
    }

    private static Group group(String zone) {
        return Group.builder().idGroup(1L).uid("grp-1").timeZone(zone).build();
    }
}
