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
import java.time.LocalDateTime;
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

    // Saturday 15:00 in Ljubljana is 14:00 UTC; the same reading in New York is 20:00 UTC. So a
    // correction between the two moves every stored moment six hours later.
    private static final String LJUBLJANA = "Europe/Ljubljana";
    private static final String NEW_YORK = "America/New_York";
    private static final LocalDateTime DUE_IN_LJUBLJANA = LocalDateTime.parse("2026-11-28T14:00");
    private static final LocalDateTime DUE_IN_NEW_YORK = LocalDateTime.parse("2026-11-28T20:00");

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
    private ArgumentCaptor<Collection<LocalDateTime>> moments;

    @Test
    void keepTimesOfDay_taskDueInTheOldZone_keepsItsTimeOfDay() {
        Task task = task(1L, DUE_IN_LJUBLJANA);
        datedOpen(task);
        roundsAt();

        int moved = shift.keepTimesOfDay(group(NEW_YORK), LJUBLJANA);

        assertThat(moved).isEqualTo(1);
        assertThat(task.getNextDueDate()).isEqualTo(DUE_IN_NEW_YORK);
    }

    @Test
    void keepTimesOfDay_roundParkedOnTheAnchor_movesWithIt() {
        Task task = task(1L, DUE_IN_LJUBLJANA);
        TaskCompletion parked = round(task, DUE_IN_LJUBLJANA, TaskOutcome.MISSED);
        datedOpen(task);
        roundsAt(parked);

        shift.keepTimesOfDay(group(NEW_YORK), LJUBLJANA);

        // Left behind, the sweep would write the same round off a second time and a late completion
        // would make a duplicate instead of reusing this row.
        assertThat(parked.getDueDate()).isEqualTo(DUE_IN_NEW_YORK);
        verify(taskCompletionRepository).saveAll(List.of(parked));
    }

    @Test
    void keepTimesOfDay_destinationAlreadyRecorded_leavesTheTaskAlone() {
        Task task = task(1L, DUE_IN_LJUBLJANA);
        datedOpen(task);
        roundsAt(round(task, DUE_IN_NEW_YORK, TaskOutcome.DONE));

        int moved = shift.keepTimesOfDay(group(NEW_YORK), LJUBLJANA);

        // Moving onto it would park the anchor on a round the recording guard refuses and the sweep
        // skips, leaving a task nothing can resolve.
        assertThat(moved).isZero();
        assertThat(task.getNextDueDate()).isEqualTo(DUE_IN_LJUBLJANA);
    }

    @Test
    void keepTimesOfDay_zonesSharingAnOffset_movesNothing() {
        Task task = task(1L, DUE_IN_LJUBLJANA);
        datedOpen(task);
        roundsAt();

        // Paris keeps Ljubljana's offset all year, so the zone really did change and the stored
        // moment still should not.
        int moved = shift.keepTimesOfDay(group("Europe/Paris"), LJUBLJANA);

        assertThat(moved).isZero();
        assertThat(task.getNextDueDate()).isEqualTo(DUE_IN_LJUBLJANA);
    }

    @Test
    void keepTimesOfDay_always_asksOnlyForTheAnchorsAndTheirDestinations() {
        datedOpen(task(1L, DUE_IN_LJUBLJANA));
        roundsAt();

        shift.keepTimesOfDay(group(NEW_YORK), LJUBLJANA);

        // Finished rounds are history and must not be read, let alone moved.
        verify(taskCompletionRepository).findActiveRoundsAt(anyList(), moments.capture());
        assertThat(moments.getValue()).containsExactlyInAnyOrder(DUE_IN_LJUBLJANA, DUE_IN_NEW_YORK);
    }

    @Test
    void keepTimesOfDay_noDatedOpenTasks_readsNoRounds() {
        when(taskRepository.findDatedOpenInGroup(1L, TaskStatus.OPEN)).thenReturn(List.of());

        int moved = shift.keepTimesOfDay(group(NEW_YORK), LJUBLJANA);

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

    private static Task task(long id, LocalDateTime due) {
        return Task.builder().idTask(id).uid("task-" + id)
                .status(TaskStatus.TODO).nextDueDate(due).build();
    }

    private static TaskCompletion round(Task task, LocalDateTime due, TaskOutcome outcome) {
        return TaskCompletion.builder().idTaskCompletion(50L + due.getHour())
                .task(task).dueDate(due).outcome(outcome).isActive(true).build();
    }

    private static Group group(String zone) {
        return Group.builder().idGroup(1L).uid("grp-1").timeZone(zone).build();
    }
}
