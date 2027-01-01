package com.tasklean.api.domain.taskcompletion;

import com.tasklean.api.config.TaskSweepProperties;
import com.tasklean.api.domain.auditlog.AuditAction;
import com.tasklean.api.domain.auditlog.AuditChanges;
import com.tasklean.api.domain.auditlog.AuditEntityType;
import com.tasklean.api.domain.auditlog.AuditLogService;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import com.tasklean.api.domain.task.RecurrenceSchedule;
import com.tasklean.api.domain.task.RecurrenceType;
import com.tasklean.api.domain.task.TaskAssignmentReset;
import com.tasklean.api.domain.task.TaskNotifications;
import com.tasklean.api.domain.task.Task;
import com.tasklean.api.domain.task.TaskRepository;
import com.tasklean.api.domain.task.TaskDue;
import com.tasklean.api.domain.task.TaskStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Writes off the rounds nobody did, shortly after each one's due moment. The round stays
 * recordable: the anchor is left parked on it until its successor comes due, so a chore done late
 * reuses the row written here rather than being refused.
 *
 * <p>Its own component rather than a method on {@link TaskCompletionService} for the same reason as
 * {@code UploadSweeper}: the work is per-task and each task commits on its own, so one chore that
 * cannot be swept costs that chore and not the run.
 *
 * <p>Each round written off is filed on the chore's trail with no actor behind it. Nobody decided
 * this one - the day passed - so the entry names the household and the chore and no member.
 */
@Slf4j
@Component
public class TaskMissSweeper {

    // The cadences that can name a next round. A one-off has only the one, and a custom rule is
    // not implemented, so neither ever rolls - they keep their anchor and stay recordable.
    private static final Set<RecurrenceType> ROLLING =
            EnumSet.of(RecurrenceType.DAILY, RecurrenceType.WEEKLY, RecurrenceType.MONTHLY);

    private final TaskRepository taskRepository;
    private final TaskCompletionRepository taskCompletionRepository;
    private final RecurrenceSchedule recurrenceSchedule;
    private final TaskAssignmentReset assignmentReset;
    private final TaskNotifications taskNotifications;
    private final AuditLogService auditLogService;
    private final TaskSweepProperties properties;
    private final GroupClock groupClock;
    private final TaskDue taskDue;
    private final Clock clock;

    // One transaction per chore, through a template rather than @Transactional: calling an
    // annotated method on this same bean would bypass the proxy and run every sweep untransacted.
    private final TransactionTemplate transactionTemplate;

    public TaskMissSweeper(TaskRepository taskRepository,
                           TaskCompletionRepository taskCompletionRepository,
                           RecurrenceSchedule recurrenceSchedule,
                           TaskAssignmentReset assignmentReset,
                           TaskNotifications taskNotifications,
                           AuditLogService auditLogService,
                           TaskSweepProperties properties,
                           GroupClock groupClock,
                           TaskDue taskDue,
                           Clock clock,
                           PlatformTransactionManager transactionManager) {
        this.taskRepository = taskRepository;
        this.taskCompletionRepository = taskCompletionRepository;
        this.recurrenceSchedule = recurrenceSchedule;
        this.assignmentReset = assignmentReset;
        this.taskNotifications = taskNotifications;
        this.auditLogService = auditLogService;
        this.properties = properties;
        this.groupClock = groupClock;
        this.taskDue = taskDue;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** Scheduled write-off — records the rounds whose due moment has gone by, every half hour. */
    // The same half-hour grid the app puts due times on, which is what makes a write-off land on
    // time rather than up to one step late.
    @Scheduled(fixedRate = 30 * 60 * 1000)
    public void sweepMissedRounds() {
        List<String> uids = taskRepository.findUidsWithRoundPast(
                latestDayPastAnywhere(), TaskStatus.OPEN, ROLLING, Limit.of(properties.getBatch()));
        if (uids.isEmpty()) {
            return;
        }

        int rounds = 0;
        int failed = 0;
        for (String uid : uids) {
            try {
                rounds += transactionTemplate.execute(status -> sweepOne(uid));
            } catch (RuntimeException ex) {
                // The anchor is untouched, so the next run tries this chore again.
                failed++;
                log.warn("Missed-round sweep failed for one chore: uid={}", uid, ex);
            }
        }
        log.info("Missed-round sweep: tasks={} rounds={} failed={}", uids.size(), rounds, failed);
    }

    // Locks the chore first: between the work list and here, somebody may have recorded the very
    // round being written off, which would move the anchor out from under this.
    private int sweepOne(String uid) {
        Task task = taskRepository.findForUpdateByUid(uid).orElse(null);
        if (task == null || !sweepable(task)) {
            return 0;
        }

        // Already loaded for the notification and the trail below, so reading its zone for the
        // roll-stop costs nothing on the path that writes anything.
        Group group = task.getGroup();

        int written = 0;
        int steps = 0;
        boolean rolled = false;
        boolean handedBack = false;
        while (steps++ < properties.getMaxRoundsPerTask() && isPast(task)) {
            LocalDate due = task.getDueDate();
            // Already there when the round was recorded before the sweep reached it, or when an
            // admin moved the anchor back onto one. Writing anyway would breach uq_tc_task_due.
            if (!taskCompletionRepository.existsByTaskIdTaskAndDueDateAndIsActiveTrue(
                    task.getIdTask(), due)) {
                // Written before the hand-back below, which clears the field it reads:
                // attributed after it, a miss would name whoever comes next, not who let it pass.
                TaskCompletion missed = taskCompletionRepository.save(missFor(task, due));
                // One entry per round, as the history keeps one row per round: a reader has to see
                // that three went by, and the round each one names is what tells them apart.
                auditLogService.recordEvent(AuditEntityType.TASK, task.getIdTask(),
                        AuditAction.TASK_MISSED, "Task \"" + task.getName() + "\" missed",
                        task.getGroup(), AuditChanges.create().value("dueDate", due));
                // Raised here, before the hand-back below clears the assignee: the stake set has
                // to name whoever was on the hook for the round, not whoever gets the next one.
                taskNotifications.roundMissed(missed);
                written++;
            }
            // A round ending hands the chore back however it ended, so a missed one goes to its
            // owner too - a chore is not shed by being ignored, it returns to whose it is.
            handedBack |= assignmentReset.toDefault(task);

            LocalDate next = nextRound(task, due);
            // The anchor stays on the missed round until its successor comes due. That is what
            // keeps it recordable: a chore done late lands on the round it was actually for,
            // reusing the row written here rather than being refused as not yet due.
            if (next == null || next.isAfter(groupClock.today(group))) {
                break;
            }
            task.setDueDate(next);
            rolled = true;
        }

        if (written > 0 || rolled || handedBack) {
            taskRepository.save(task);
            log.info("Rounds written off: taskUid={} rounds={} nextDue={}",
                    task.getUid(), written, task.getDueDate());
        }
        return written;
    }

    // Null when the chore has no next round to roll to, which leaves its anchor where it is and
    // so leaves it recordable for good. A custom rule has no arithmetic yet, and calling for it
    // would throw and cost the chore its whole sweep.
    private LocalDate nextRound(Task task, LocalDate due) {
        return ROLLING.contains(task.getRecurrenceType())
                ? recurrenceSchedule.next(task.getRecurrenceType(), task.getRecurrencePattern(), due)
                : null;
    }

    // Attributed to whoever was on the hook, and to nobody when the chore was unassigned - a miss
    // then belongs to no one in particular. No minutes: the work did not happen.
    private TaskCompletion missFor(Task task, LocalDate due) {
        return TaskCompletion.builder()
                .uid(UUID.randomUUID().toString())
                .task(task)
                .attributedTo(task.getAssignedTo())
                .outcome(TaskOutcome.MISSED)
                .dueDate(due)
                .dateCompleted(LocalDateTime.now(clock))
                .isActive(true)
                .build();
    }

    // Re-checked under the lock, since the work list was read without one.
    private boolean sweepable(Task task) {
        return Boolean.TRUE.equals(task.getIsActive())
                && TaskStatus.OPEN.contains(task.getStatus())
                && isPast(task);
    }

    // By instant, the grace past the deadline: the app sends a real one, and a task with no time of
    // day is not past until its day has ended. The deadline is built on the group's own clock, so
    // this is the check the widened work list leaves to be settled per task.
    private boolean isPast(Task task) {
        return task.getDueDate() != null
                && taskDue.deadlineOf(task.getGroup(), task.getDueDate(), task.getDueTime())
                        .isBefore(cutoff());
    }

    // The same comparison the work list makes, so the two cannot disagree about one round.
    private LocalDateTime cutoff() {
        return LocalDateTime.now(clock).minus(properties.getGrace());
    }

    // The widest due day that could already be past somewhere. Zones run from UTC-12 to UTC+14, so
    // no group's calendar is ever more than a day ahead of the server's - which is what lets the
    // work list stay one query for every group at once.
    private LocalDate latestDayPastAnywhere() {
        return LocalDate.now(clock).plusDays(1);
    }
}
