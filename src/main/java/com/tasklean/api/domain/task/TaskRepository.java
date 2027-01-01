package com.tasklean.api.domain.task;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Data access for tasks. The board reads through specifications rather than a declared finder:
 * it is a household scope plus whichever filters the caller sent, and spelling every combination
 * out as its own query is what the specification seam avoids.
 */
@Repository
public interface TaskRepository extends JpaRepository<Task, Long>, JpaSpecificationExecutor<Task> {

    /**
     * One task by uid, whether it is still active. Unfiltered and graph-free on purpose:
     * this is what {@code TaskSecurity} resolves, and it reads ids only. Keeping a deleted task
     * visible here is what makes a former member's 404 distinct from a stranger's 403.
     *
     * @param uid the task's public UID
     * @return the task, or empty if no task has that UID
     */
    Optional<Task> findByUid(String uid);

    /**
     * One live task by uid, with the group, the people behind its author and assignee, and the
     * category loaded — {@code TaskResponse} names each of them by uid or by name rather than by
     * id, which a proxy cannot serve, and no session outlives the service call.
     *
     * @param uid the task's public UID
     * @return the task, or empty if no active task has that UID
     */
    @EntityGraph(attributePaths = {"group", "createdBy.user", "assignedTo.user",
            "defaultAssignee.user", "category"})
    Optional<Task> findDetailedByUidAndIsActiveTrue(String uid);

    /**
     * A live task by uid, for the paths that are about to change it.
     *
     * @param uid the task's public UID
     * @return the task, or empty if no active task has that UID
     */
    Optional<Task> findByUidAndIsActiveTrue(String uid);

    /**
     * One active task by uid, with its row locked until the transaction ends. Recording an
     * instance reads the schedule and then writes it forward, so two callers completing the same
     * chore at once would otherwise both read the same due date - one of them then losing to the
     * unique index as a 500 instead of being told the chore is already done.
     *
     * <p>Deliberately graph-free: {@code FOR UPDATE} cannot be applied to the nullable side of an
     * outer join, which is what fetching an optional assignee would make it.
     *
     * @param uid the task's public UID
     * @return the task, or empty if no active task has that uid
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Task t where t.uid = :uid and t.isActive = true")
    Optional<Task> findForUpdateByUid(String uid);

    /**
     * How many live tasks are classified under a category. Archived and completed ones count:
     * they still carry the category on every share and history screen, so deleting it out from
     * under them would leave a classification nothing can resolve.
     *
     * @param categoryId the category id
     * @return the number of tasks still pointing at it
     */
    @Query("select count(t) from Task t where t.category.idCategory = :categoryId and t.isActive = true")
    long countActiveByCategory(Long categoryId);

    /**
     * The live tasks a membership is still on the hook for. Used when that membership ends, so the
     * household is not left with chores assigned to somebody who has gone.
     *
     * @param membershipId the membership's internal id
     * @param statuses     the states that still count as waiting to be done
     * @return the matching tasks
     */
    @Query("""
            select t
            from Task t
            where t.assignedTo.idGroupMember = :membershipId
              and t.isActive = true and t.status in :statuses
            """)
    List<Task> findOpenAssignedTo(Long membershipId, Collection<TaskStatus> statuses);

    /**
     * The live tasks in a household that are still waiting and carry a due date - what a time zone
     * correction has to convert. Finished and archived ones are left out: their due date is a
     * record of when they were due, not a deadline anyone is still working to.
     *
     * @param groupId  the group's internal id
     * @param statuses the states that still count as waiting to be done
     * @return the matching tasks
     */
    @Query("""
            select t
            from Task t
            where t.group.idGroup = :groupId
              and t.isActive = true and t.status in :statuses
              and t.dueDate is not null
            """)
    List<Task> findDatedOpenInGroup(Long groupId, Collection<TaskStatus> statuses);

    /**
     * Every live chore the membership is the standing owner of, whatever its status. Unlike an
     * assignee on a finished chore, a default assignee records nobody's work - only who acts next.
     *
     * @param membershipId the membership's primary key
     * @return the matching tasks
     */
    @Query("""
            select t
            from Task t
            where t.defaultAssignee.idGroupMember = :membershipId
              and t.isActive = true
            """)
    List<Task> findOwnedBy(Long membershipId);

    /**
     * The uids of chores whose current round is already past, oldest first — the missed-round
     * sweep's work list.
     *
     * <p>A chore on a rolling cadence is always a candidate, since its anchor may need moving on
     * even once the round is written off. One that cannot roll - a one-off, or a custom rule -
     * is a candidate only until its round has a row, or it would sit at the head of every run's
     * work list for ever and starve the chores behind it. Archived and soft-deleted ones are out,
     * and {@link TaskStatus#OPEN} is what "still waiting to be done" means everywhere else too.
     *
     * <p>Returns uids rather than rows because each one is then loaded and locked in its own
     * transaction; holding a lock across the whole batch would block the members doing the chores.
     *
     * <p>A due date is a day on its own group's calendar, and this one query serves every group at
     * once, so it widens rather than converts: zones run from UTC-12 to UTC+14, so a task past
     * anywhere is due no later than the day after the server's. Whether each one really is past is
     * then settled per task, where the group is already loaded. The extras cannot crowd the batch
     * out - candidates come oldest first, so a round genuinely past always sorts ahead of one that
     * is not.
     *
     * @param maxDay  the latest due day that could be past in any zone, the day after the
     *                server's own
     * @param open    the statuses that still count as waiting
     * @param rolling the cadences that can name a next round
     * @param limit   how many to return
     * @return the uids, oldest round first
     */
    @Query("""
            select t.uid from Task t
            where t.isActive = true
              and t.dueDate is not null
              and t.dueDate <= :maxDay
              and t.status in :open
              and (t.recurrenceType in :rolling
                   or not exists (select 1 from TaskCompletion tc
                                  where tc.task = t
                                    and tc.dueDate = t.dueDate
                                    and tc.isActive = true))
            order by t.dueDate, t.dueTime nulls last, t.idTask
            """)
    List<String> findUidsWithRoundPast(LocalDate maxDay, Collection<TaskStatus> open,
                                       Collection<RecurrenceType> rolling, Limit limit);

    /**
     * A household's chores whose name contains the given text, deleted ones included, ordered by
     * name and capped. The search is passed as an empty string rather than omitted when a caller
     * asks for no narrowing, since {@code like '%%'} matches every row.
     *
     * <p>Deliberately not filtered on {@code is_active}: this feeds the picker that filters the
     * household's activity trail, where a chore that has since been deleted still has a history.
     * Graph-free, since the response names nothing but the chore itself.
     *
     * @param groupId the group id
     * @param q       the text to match anywhere in the name, or an empty string for all of them
     * @param limit   how many to return
     * @return the matching chores, by name
     */
    @Query("""
            select t
            from Task t
            where t.group.idGroup = :groupId
              and lower(t.name) like lower(concat('%', :q, '%'))
            order by t.name, t.idTask
            """)
    List<Task> searchNames(Long groupId, String q, Limit limit);
}
