package com.tasklean.api.domain.task;

import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import com.tasklean.api.domain.taskcompletion.TaskCompletion;
import com.tasklean.api.domain.taskcompletion.TaskCompletionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Rewrites a group's outstanding due dates after its time zone changed, so each task still falls at
 * the same moment it did before. A due date is stored as the day and time somebody typed, so a
 * corrected zone otherwise leaves every task at the hour it already read - which is what an admin
 * wants when the zone was simply recorded wrong, and not when the group has really moved.
 *
 * <p>Only a task with a time of day has a moment to keep. "Sometime Tuesday" is a day rather than an
 * instant, so a zone cannot move it and those tasks are left alone.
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
     * Moves every outstanding timed due date in the group so it keeps the moment it fell at.
     * A round already written off against a task's current day moves with it where the day changes,
     * or the sweep would write the same round off a second time and a late completion would
     * duplicate it.
     *
     * <p>Finished and archived tasks are left alone: their due date records when they were due, not
     * a deadline anyone is still working to. So are recorded rounds other than the one a task is
     * parked on, which are history.
     *
     * @param group        the group, already carrying its new zone
     * @param previousZone the IANA zone the stored days and times were written on
     * @return how many tasks were moved
     * @throws java.time.DateTimeException if the previous zone is not a known IANA name
     */
    @Transactional
    public int keepMoments(Group group, String previousZone) {
        ZoneId from = ZoneId.of(previousZone);
        ZoneId to = groupClock.zoneOf(group);
        List<Task> tasks = taskRepository.findDatedOpenInGroup(group.getIdGroup(), TaskStatus.OPEN)
                .stream().filter(task -> task.getDueTime() != null).toList();
        if (tasks.isEmpty()) {
            return 0;
        }

        Map<Long, Due> moves = tasks.stream().collect(Collectors.toMap(
                Task::getIdTask,
                task -> sameMoment(task.getDueDate(), task.getDueTime(), from, to)));
        Map<RoundKey, TaskCompletion> rounds = roundsAt(tasks, moves);

        List<Task> moved = new ArrayList<>();
        List<TaskCompletion> movedRounds = new ArrayList<>();
        for (Task task : tasks) {
            LocalDate wasDay = task.getDueDate();
            Due now = moves.get(task.getIdTask());
            // Two zones can share an offset, so a real zone change still moves nothing here.
            if (wasDay.equals(now.date()) && task.getDueTime().equals(now.time())) {
                continue;
            }
            // A recorded round already sitting on the day this one is moving to. Moving onto it
            // would break the one-round-per-day rule when a round travels with the task, and
            // otherwise park the anchor on a round the recording guard refuses and the sweep skips.
            if (!wasDay.equals(now.date())
                    && rounds.containsKey(new RoundKey(task.getIdTask(), now.date()))) {
                log.warn("Time zone shift skipped: taskUid={} from={} to={} reason=roundAlreadyRecorded",
                        task.getUid(), wasDay, now.date());
                continue;
            }
            TaskCompletion parked = rounds.get(new RoundKey(task.getIdTask(), wasDay));
            // Only where the day itself moved: a round is filed by its day, so a task whose time
            // alone changed leaves its round exactly where it belongs.
            if (parked != null && !wasDay.equals(now.date())) {
                parked.setDueDate(now.date());
                movedRounds.add(parked);
            }
            task.setDueDate(now.date());
            task.setDueTime(now.time());
            moved.add(task);
        }

        taskCompletionRepository.saveAll(movedRounds);
        taskRepository.saveAll(moved);
        log.info("Time zone shift: groupUid={} from={} to={} tasksMoved={} ofTimed={}",
                group.getUid(), previousZone, to, moved.size(), tasks.size());
        return moved.size();
    }

    // One query for both halves of the job: where each task's round is now, and whether something
    // already occupies the day it is going to.
    private Map<RoundKey, TaskCompletion> roundsAt(List<Task> tasks, Map<Long, Due> moves) {
        Set<LocalDate> days = moves.values().stream()
                .map(Due::date).collect(Collectors.toCollection(LinkedHashSet::new));
        tasks.forEach(task -> days.add(task.getDueDate()));
        List<Long> taskIds = tasks.stream().map(Task::getIdTask).toList();
        return taskCompletionRepository.findActiveRoundsAt(taskIds, days).stream()
                .collect(Collectors.toMap(
                        round -> new RoundKey(round.getTask().getIdTask(), round.getDueDate()),
                        round -> round));
    }

    // The same instant, read on the new clock: the day and time move together, so a task due late
    // in the evening can land on the day before or after.
    private Due sameMoment(LocalDate date, LocalTime time, ZoneId from, ZoneId to) {
        ZonedDateTime read = date.atTime(time).atZone(from).withZoneSameInstant(to);
        return new Due(read.toLocalDate(), read.toLocalTime());
    }

    /** A due date's two halves, moved as one. */
    private record Due(LocalDate date, LocalTime time) {
    }

    /** Identifies one round the way the database does, so a day is only ever matched per task. */
    private record RoundKey(Long taskId, LocalDate dueDate) {
    }
}
