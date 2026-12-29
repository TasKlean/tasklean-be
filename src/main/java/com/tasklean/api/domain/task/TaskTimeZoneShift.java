package com.tasklean.api.domain.task;

import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import com.tasklean.api.domain.taskcompletion.TaskCompletion;
import com.tasklean.api.domain.taskcompletion.TaskCompletionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Rewrites a group's outstanding due moments after its time zone changed, so each task still reads
 * at the time of day it did before. Without it a corrected zone leaves every task showing a
 * different hour, since what is stored is the moment rather than the hour somebody typed.
 *
 * <p>Its own component because the work has a different shape from the service around it: two
 * queries and a pass over a household's tasks, against one row per statement everywhere else in
 * {@code GroupService}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskTimeZoneShift {

    private final TaskRepository taskRepository;
    private final TaskCompletionRepository taskCompletionRepository;
    private final GroupClock groupClock;

    /**
     * Moves every outstanding due moment in the group so it keeps the time of day it reads as.
     * A round already written off against a task's current moment moves with it, or the sweep
     * would write the same round off a second time and a late completion would duplicate it.
     *
     * <p>Finished and archived tasks are left alone: their due date records when they were due,
     * not a deadline anyone is still working to. So are recorded rounds other than the one a task
     * is parked on, which are history.
     *
     * @param group        the group, already carrying its new zone
     * @param previousZone the IANA zone the stored moments were written against
     * @return how many tasks were moved
     * @throws java.time.DateTimeException if the previous zone is not a known IANA name
     */
    @Transactional
    public int keepTimesOfDay(Group group, String previousZone) {
        ZoneId from = ZoneId.of(previousZone);
        ZoneId to = groupClock.zoneOf(group);
        List<Task> tasks = taskRepository.findDatedOpenInGroup(group.getIdGroup(), TaskStatus.OPEN);
        if (tasks.isEmpty()) {
            return 0;
        }

        Map<Long, LocalDateTime> moves = tasks.stream().collect(Collectors.toMap(
                Task::getIdTask, task -> sameTimeOfDay(task.getNextDueDate(), from, to)));
        Map<RoundKey, TaskCompletion> rounds = roundsAt(tasks, moves);

        List<Task> moved = new ArrayList<>();
        List<TaskCompletion> movedRounds = new ArrayList<>();
        for (Task task : tasks) {
            LocalDateTime was = task.getNextDueDate();
            LocalDateTime now = moves.get(task.getIdTask());
            // Two zones can share an offset, so a real zone change still moves nothing here.
            if (was.equals(now)) {
                continue;
            }
            // A recorded round already sitting where this one is going. Moving onto it would break
            // uq_tc_task_due when a round travels with the task, and otherwise park the anchor on a
            // round the recording guard refuses and the sweep skips - a task nothing could resolve.
            if (rounds.containsKey(new RoundKey(task.getIdTask(), now))) {
                log.warn("Time zone shift skipped: taskUid={} from={} to={} reason=roundAlreadyRecorded",
                        task.getUid(), was, now);
                continue;
            }
            TaskCompletion parked = rounds.get(new RoundKey(task.getIdTask(), was));
            if (parked != null) {
                parked.setDueDate(now);
                movedRounds.add(parked);
            }
            task.setNextDueDate(now);
            moved.add(task);
        }

        taskCompletionRepository.saveAll(movedRounds);
        taskRepository.saveAll(moved);
        log.info("Time zone shift: groupUid={} from={} to={} tasksMoved={} ofDated={}",
                group.getUid(), previousZone, to, moved.size(), tasks.size());
        return moved.size();
    }

    // One query for both halves of the job: where each task's round is now, and whether something
    // already occupies where it is going.
    private Map<RoundKey, TaskCompletion> roundsAt(List<Task> tasks, Map<Long, LocalDateTime> moves) {
        Set<LocalDateTime> moments = new LinkedHashSet<>(moves.values());
        tasks.forEach(task -> moments.add(task.getNextDueDate()));
        List<Long> taskIds = tasks.stream().map(Task::getIdTask).toList();
        return taskCompletionRepository.findActiveRoundsAt(taskIds, moments).stream()
                .collect(Collectors.toMap(
                        round -> new RoundKey(round.getTask().getIdTask(), round.getDueDate()),
                        round -> round));
    }

    // Read the stored moment on the old clock, then write that same reading back on the new one.
    private LocalDateTime sameTimeOfDay(LocalDateTime storedUtc, ZoneId from, ZoneId to) {
        LocalDateTime reading = storedUtc
                .atOffset(ZoneOffset.UTC).atZoneSameInstant(from).toLocalDateTime();
        return reading.atZone(to).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    /** Identifies one round the way the database does, so a moment is only ever matched per task. */
    private record RoundKey(Long taskId, LocalDateTime dueDate) {
    }
}
