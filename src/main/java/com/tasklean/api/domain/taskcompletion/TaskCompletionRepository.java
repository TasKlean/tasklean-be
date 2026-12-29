package com.tasklean.api.domain.taskcompletion;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Data access for the instances of a task - what was due, and what became of it. A task's history
 * is keyset-paged rather than read whole: a daily chore accumulates a row a day for as long as the
 * household keeps it.
 *
 * <p>It pages on {@code (date_completed, uid)}, not on the due date. A keyset has to
 * order by something that cannot be null: comparing a null due date yields unknown, so a row that
 * has one - every instance of an undated one-off, and every row written before V32 - would be
 * unreachable by any cursor, silently, with the page before it reporting no next page at all.
 */
@Repository
public interface TaskCompletionRepository extends JpaRepository<TaskCompletion, Long> {

    /**
     * One instance by uid, whether or not it is still active, with the people behind it loaded.
     * Unfiltered so an undone instance answers 404 from the service rather than 403 from the
     * resolver, the same split every other soft-deleted row here follows.
     *
     * @param uid the instance's uid
     * @return the instance, or empty if there is no such row
     */
    @EntityGraph(attributePaths = {"task.group", "attributedTo.user"})
    Optional<TaskCompletion> findDetailedByUid(String uid);

    /**
     * One instance by uid with its task loaded, for the authorization resolvers. The task is
     * fetched rather than left a proxy because the rule needs the household behind it, and a
     * resolver runs with no session open: from a loaded task {@code getGroup().getIdGroup()} is
     * served by the proxy, but from a proxied one it is a second hop that has to load the row.
     *
     * @param uid the instance's uid
     * @return the instance, active or not, or empty if there is no such row
     */
    @EntityGraph(attributePaths = "task")
    Optional<TaskCompletion> findWithTaskByUid(String uid);

    /**
     * The first page of one task's history, most recently recorded first.
     *
     * <p>Two finders rather than one with a {@code :completedAt is null} guard: an absent cursor has
     * to contribute no predicate at all, and Postgres cannot infer a bare parameter's type inside
     * such a test - it refuses the statement outright.
     *
     * @param taskId the task whose history to read
     * @param limit  how many rows to read
     * @return the instances, most recently recorded first
     */
    @EntityGraph(attributePaths = {"task", "attributedTo.user"})
    @Query("""
            select tc from TaskCompletion tc
            where tc.task.idTask = :taskId and tc.isActive = true
            order by tc.dateCompleted desc, tc.uid desc
            """)
    List<TaskCompletion> findHistory(Long taskId, Limit limit);

    /**
     * A later page of one task's history, resuming after the position the cursor named.
     *
     * @param taskId      the task whose history to read
     * @param completedAt the moment to resume after
     * @param uid         the uid to break a tie on that moment
     * @param limit       how many rows to read
     * @return the instances after that position, most recently recorded first
     */
    @EntityGraph(attributePaths = {"task", "attributedTo.user"})
    // A tuple, not an or-form: Postgres pushes a row constructor into the index condition, where
    // the or-form is only a filter. Legal because both columns are NOT NULL - see the bible.
    @Query("""
            select tc from TaskCompletion tc
            where tc.task.idTask = :taskId and tc.isActive = true
              and (tc.dateCompleted, tc.uid) < (:completedAt, :uid)
            order by tc.dateCompleted desc, tc.uid desc
            """)
    List<TaskCompletion> findHistoryAfter(Long taskId, LocalDateTime completedAt, String uid, Limit limit);

    /**
     * How many instances a task has recorded, undone ones excluded.
     *
     * @param taskId the task
     * @return the count
     */
    @Query("select count(tc) from TaskCompletion tc where tc.task.idTask = :taskId and tc.isActive = true")
    long countByTask(Long taskId);

    /**
     * The most recently recorded instance of a task - the only one an undo may take back, since
     * taking back an earlier one would put the schedule behind instances that already happened.
     *
     * <p>This one breaks a tie on the row id, not the uid the history cursor uses: here the
     * tiebreak decides which row an undo takes back, so it has to be insertion order. A sweep can
     * write off several rounds in one instant, and a random uid would pick an arbitrary one.
     *
     * @param taskId the task
     * @return that instance, or empty if the task has none
     */
    @Query("""
            select tc from TaskCompletion tc
            where tc.task.idTask = :taskId and tc.isActive = true
            order by tc.dateCompleted desc, tc.idTaskCompletion desc
            limit 1
            """)
    Optional<TaskCompletion> findLatestByTask(Long taskId);

    /**
     * Whether a task already has an active instance recorded for a due date. Reachable when the
     * anchor is moved back onto a round that was already recorded - an admin editing
     * {@code nextDueDate} is the way that happens - and this read is what turns the unique index's
     * 500 into a 409.
     *
     * @param taskId  the task
     * @param dueDate the instance's due date
     * @return {@code true} if that instance is already recorded
     */
    boolean existsByTaskIdTaskAndDueDateAndIsActiveTrue(Long taskId, LocalDateTime dueDate);

    /**
     * The one live row for a round, whatever became of it. A round written off as missed is still
     * recordable, so the recording path needs the row itself rather than whether one exists.
     *
     * @param taskId  the chore
     * @param dueDate which round
     * @return that round's row, or empty if nothing has been recorded against it
     */
    Optional<TaskCompletion> findByTaskIdTaskAndDueDateAndIsActiveTrue(Long taskId, LocalDateTime dueDate);

    /**
     * The live rounds of these chores that sit on any of these due moments. A time zone correction
     * asks it once for both halves of its job: a row on a chore's <em>current</em> anchor is the
     * round that has to move with it, and a row on where that anchor is <em>going</em> means the
     * destination is taken. The pairing is done by the caller, so a row matching one chore's moment
     * under another chore is simply ignored.
     *
     * @param taskIds  the chores to look at
     * @param dueDates the moments of interest - the current anchors and the ones they move to
     * @return the matching live rounds
     */
    @Query("""
            select tc from TaskCompletion tc
            where tc.task.idTask in :taskIds
              and tc.dueDate in :dueDates
              and tc.isActive = true
            """)
    List<TaskCompletion> findActiveRoundsAt(Collection<Long> taskIds, Collection<LocalDateTime> dueDates);
    /**
     * Minutes and rounds each member completed in a household over a window, for the share.
     *
     * <p>Only {@code DONE} counts: a skip asserts the work did not happen and a miss means nobody
     * did it, so neither is anybody's contribution. The window is on {@code date_completed} - when
     * the work was actually done, not which round it was - and is half-open, so adjacent windows
     * cannot both claim a round on the boundary. {@code minutes} falls back to the task's current
     * estimate for a round recorded before the snapshot existed, and to zero when neither is set.
     *
     * <p>Members who did nothing are absent from the result rather than present at zero; the
     * roster is what supplies those, so a quiet member still appears on the share.
     *
     * @param groupId the household
     * @param from    start of the window, inclusive
     * @param to      end of the window, exclusive
     * @return one row per member who did something, in no particular order
     */
    @Query("""
            select tc.attributedTo.idGroupMember as memberId,
                   sum(coalesce(tc.minutes, tc.task.estimatedTimeMinutes, 0)) as minutes,
                   count(tc) as rounds
            from TaskCompletion tc
            where tc.task.group.idGroup = :groupId
              and tc.isActive = true
              and tc.outcome = com.tasklean.api.domain.taskcompletion.TaskOutcome.DONE
              and tc.attributedTo is not null
              and tc.dateCompleted >= :from
              and tc.dateCompleted < :to
            group by tc.attributedTo.idGroupMember
            """)
    List<MemberMinutes> sumMinutesPerMember(Long groupId, LocalDateTime from, LocalDateTime to);

    /** One member's totals over a window, as the share's aggregate returns them. */
    interface MemberMinutes {

        Long getMemberId();

        long getMinutes();

        long getRounds();
    }
}
