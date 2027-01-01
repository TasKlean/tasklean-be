package com.tasklean.api.domain.task;

import com.tasklean.api.domain.tag.TaskTag;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * The predicates a task board is composed from. Each narrowing is its own specification so a new
 * board filter is a method here rather than another parameter threaded through the service and a
 * query per combination — the same reason the audit feed reads this way.
 */
final class TaskBoardSpecs {

    private static final String ASSIGNED_TO = "assignedTo";
    private static final String CATEGORY = "category";
    private static final String CREATED_BY = "createdBy";
    private static final String DEFAULT_ASSIGNEE = "defaultAssignee";
    private static final String DATE_CREATED = "dateCreated";
    private static final String GROUP = "group";
    private static final String ID_GROUP = "idGroup";
    private static final String ID_GROUP_MEMBER = "idGroupMember";
    private static final String ID_TASK = "idTask";
    private static final String IS_ACTIVE = "isActive";
    private static final String NAME = "name";
    private static final String DUE_DATE = "dueDate";
    private static final String DUE_TIME = "dueTime";
    private static final String PRIORITY = "priority";
    private static final String STATUS = "status";
    private static final String TAG = "tag";
    private static final String TASK = "task";
    private static final String UID = "uid";
    private static final String USER = "user";

    private TaskBoardSpecs() {
    }

    /**
     * The board's scope: one household's tasks that have not been deleted.
     *
     * @param groupId the group id
     * @return the specification
     */
    public static Specification<Task> liveInGroup(Long groupId) {
        return (root, query, cb) -> cb.and(
                cb.equal(root.get(GROUP).get(ID_GROUP), groupId),
                cb.isTrue(root.get(IS_ACTIVE)));
    }

    /**
     * Keeps the tasks in any of the given states.
     *
     * @param statuses the states to keep, never empty
     * @return the specification
     */
    public static Specification<Task> withStatusIn(Collection<TaskStatus> statuses) {
        return (root, query, cb) -> root.get(STATUS).in(statuses);
    }

    /**
     * Keeps the tasks assigned to one membership.
     *
     * @param membershipId the membership's internal id
     * @return the specification
     */
    public static Specification<Task> assignedTo(Long membershipId) {
        return (root, query, cb) -> cb.equal(root.get(ASSIGNED_TO).get(ID_GROUP_MEMBER), membershipId);
    }

    /**
     * Keeps the tasks nobody has taken.
     *
     * @return the specification
     */
    public static Specification<Task> unassigned() {
        return (root, query, cb) -> cb.isNull(root.get(ASSIGNED_TO));
    }

    /**
     * Keeps the tasks filed under one category.
     *
     * @param categoryUid the category's public UID
     * @return the specification
     */
    public static Specification<Task> inCategory(String categoryUid) {
        return (root, query, cb) -> cb.equal(root.get(CATEGORY).get(UID), categoryUid);
    }

    /**
     * Keeps the tasks carrying one tag, matched through a correlated subquery rather than a join.
     * A join would return a row per matching join row, which multiplies a task across the page and
     * corrupts both the count and the paging.
     *
     * @param tagUid the tag's public UID
     * @return the specification
     */
    public static Specification<Task> carryingTag(String tagUid) {
        return (root, query, cb) -> {
            Subquery<Long> carried = query.subquery(Long.class);
            Root<TaskTag> link = carried.from(TaskTag.class);
            carried.select(cb.literal(1L)).where(
                    cb.equal(link.get(TASK).get(ID_TASK), root.get(ID_TASK)),
                    cb.equal(link.get(TAG).get(UID), tagUid),
                    // A deleted tag stops matching, the same way it stops being listed on a task.
                    cb.isTrue(link.get(TAG).get(IS_ACTIVE)));
            return cb.exists(carried);
        };
    }

    /**
     * Keeps the tasks at any of the given priorities.
     *
     * @param priorities the priorities to keep, never empty
     * @return the specification
     */
    public static Specification<Task> withPriorityIn(Collection<TaskPriority> priorities) {
        return (root, query, cb) -> root.get(PRIORITY).in(priorities);
    }

    /**
     * Keeps the tasks that are, or are not, past their due date. Derived rather than stored: the
     * only alternative is a flag that is wrong for every row between the due moment and the next
     * time something writes to it.
     *
     * @param localNow what time it is where the group is, the clock a due date is written on
     * @param overdue  true for the ones past it, false for the ones that are not
     * @return the specification
     */
    public static Specification<Task> overdue(LocalDateTime localNow, boolean overdue) {
        return (root, query, cb) -> {
            // The same definition of late as TaskDue, in SQL: a day gone by, or today with a time
            // of day already passed. A task with no time of day has all day, so only the first
            // half can make it late.
            Predicate late = cb.and(
                    cb.or(cb.lessThan(root.get(DUE_DATE), localNow.toLocalDate()),
                            cb.and(cb.equal(root.get(DUE_DATE), localNow.toLocalDate()),
                                    cb.isNotNull(root.get(DUE_TIME)),
                                    cb.lessThan(root.get(DUE_TIME), localNow.toLocalTime()))),
                    root.get(STATUS).in(TaskStatus.OPEN));
            if (overdue) {
                return late;
            }
            // The undated case is spelled out rather than left to the negation. Comparing a null
            // due date yields unknown, and NOT unknown is still unknown, so an undated chore would
            // be dropped from both sides of its own filter.
            return cb.or(cb.isNull(root.get(DUE_DATE)), cb.not(late));
        };
    }

    /**
     * Keeps the tasks whose name contains the given text, matched case-insensitively. The
     * description is deliberately not searched: a hit the card does not show reads as a bug.
     *
     * @param needle the text to match, already trimmed and non-empty
     * @return the specification
     */
    public static Specification<Task> nameContains(String needle) {
        return (root, query, cb) -> cb.like(
                cb.lower(root.get(NAME)), "%" + needle.toLowerCase(Locale.ROOT) + "%");
    }

    /**
     * Fetches everything the response reads off an association: the household, the people behind
     * both memberships, and the category. The board maps its page after the query has returned,
     * and {@code open-in-view} is off, so anything left as a proxy is read detached.
     *
     * @return the specification, which adds no predicate of its own
     */
    public static Specification<Task> withResponseFetched() {
        return (root, query, cb) -> {
            // Not on the count query: a fetch join there leaves the fetched association with no
            // owner in the selection and Hibernate rejects the statement.
            if (!Long.class.equals(query.getResultType())) {
                root.fetch(GROUP, JoinType.LEFT);
                root.fetch(CREATED_BY, JoinType.LEFT).fetch(USER, JoinType.LEFT);
                root.fetch(ASSIGNED_TO, JoinType.LEFT).fetch(USER, JoinType.LEFT);
                root.fetch(DEFAULT_ASSIGNEE, JoinType.LEFT).fetch(USER, JoinType.LEFT);
                // The response names the category by uid, which a proxy cannot serve: an id comes
                // off the proxy itself, where anything else initializes it.
                root.fetch(CATEGORY, JoinType.LEFT);
            }
            return null;
        };
    }

    /**
     * Orders the board. Held here rather than on the {@code Pageable} because one ordering cannot
     * be named as a property at all: priority is stored as a string, so sorting the column gives
     * HIGH, LOW, MEDIUM.
     *
     * @param sort the ordering asked for
     * @return the specification, which adds no predicate of its own
     */
    public static Specification<Task> ordered(TaskSort sort) {
        return (root, query, cb) -> {
            if (Long.class.equals(query.getResultType())) {
                return null;
            }
            List<Order> order = new ArrayList<>(orderFor(sort, root, cb));
            // Every ordering ends on the row id. Without a unique last key two tasks that tie can
            // come back in either order, and under page numbers that means one of them appearing
            // on both pages while the other appears on neither.
            order.add(cb.asc(root.get(ID_TASK)));
            query.orderBy(order);
            return null;
        };
    }

    // 1 for a null, 0 otherwise, so ordering on it puts the nulls at whichever end is asked for.
    private static Expression<Integer> nullsRank(CriteriaBuilder cb, Expression<?> value) {
        return cb.selectCase().when(cb.isNull(value), 1).otherwise(0).as(Integer.class);
    }

    private static List<Order> orderFor(TaskSort sort, Root<Task> root, CriteriaBuilder cb) {
        Expression<String> name = root.get(NAME);
        Expression<LocalDate> due = root.get(DUE_DATE);
        Expression<LocalTime> time = root.get(DUE_TIME);
        // Postgres puts nulls last on ASC and first on DESC, so an undated chore would lead the
        // "latest due" board. Sorting on "is it undated" first settles it either way.
        Order undatedLast = cb.asc(nullsRank(cb, due));
        // The second null layer: a task with no time of day is due at the end of it, so it sorts
        // after every timed task that day - and before them when the board reads latest first.
        Expression<Integer> timelessRank = nullsRank(cb, time);

        return switch (sort == null ? TaskSort.DUE_ASC : sort) {
            case DUE_ASC -> List.of(undatedLast, cb.asc(due), cb.asc(timelessRank), cb.asc(time),
                    cb.asc(name));
            case DUE_DESC -> List.of(undatedLast, cb.desc(due), cb.desc(timelessRank), cb.desc(time),
                    cb.asc(name));
            case PRIORITY_HIGH_FIRST -> List.of(cb.asc(priorityRank(root, cb)), undatedLast,
                    cb.asc(due), cb.asc(timelessRank), cb.asc(time));
            case CREATED_DESC -> List.of(cb.desc(root.get(DATE_CREATED)));
            case NAME_ASC -> List.of(cb.asc(cb.lower(name)));
        };
    }

    // LOW is spelled out so otherwise() catches only an unset priority, which sorts last.
    // Left implicit it would rank with LOW: a CASE comparing null matches no branch, silently.
    private static Expression<Integer> priorityRank(Root<Task> root, CriteriaBuilder cb) {
        return cb.<TaskPriority, Integer>selectCase(root.get(PRIORITY))
                .when(TaskPriority.HIGH, 0)
                .when(TaskPriority.MEDIUM, 1)
                .when(TaskPriority.LOW, 2)
                .otherwise(3);
    }
}
