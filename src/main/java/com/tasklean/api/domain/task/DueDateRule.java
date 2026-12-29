package com.tasklean.api.domain.task;

import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Whether a due date a caller sent may be stored. A task is scheduled forwards, so a new one
 * cannot already be late - but an edit carries the whole task, so it must not refuse one that is.
 *
 * <p>Judged by calendar date on the <em>group's</em> clock, which is the clock every other rule
 * about a due date answers from. Comparing instants would call this evening's due date past, and
 * judging it on the caller's own offset let somebody west of the group store a time the group's
 * calendar had already gone past.
 */
@Component
@RequiredArgsConstructor
public class DueDateRule {

    private final GroupClock groupClock;

    /**
     * Refuses a due date that has already gone by, for a task being created.
     *
     * @param requested the due date the caller sent, or null if they sent none
     * @param group     the group the task belongs to, whose clock says what day it is
     * @throws InvalidRequestException if it falls before the group's today
     */
    public void requireNotPast(OffsetDateTime requested, Group group) {
        if (requested != null && dayOf(requested, group).isBefore(groupClock.today(group))) {
            throw new InvalidRequestException("A due date cannot be in the past",
                    ErrorCodes.TASK_DUE_DATE_PAST);
        }
    }

    /**
     * Refuses a due date being moved into the past, for a task being edited. One the task already
     * has passes through untouched: an edit sends the whole task, so refusing it would leave every
     * overdue task unable to be renamed or reassigned - and a round written off as missed keeps its
     * anchor parked in the past by design.
     *
     * @param requested the due date the caller sent, or null if they sent none
     * @param stored    the due date the task currently has, or null if it has none
     * @param group     the group the task belongs to, whose clock says what day it is
     * @throws InvalidRequestException if it falls before the group's today and is not the date the
     *                                 task already had
     */
    public void requireNotMovedIntoPast(OffsetDateTime requested, LocalDateTime stored,
                                        Group group) {
        // Both dates on the group's calendar, never a stored UTC date against a local one: those
        // disagree across midnight, so a task's own date would read as a move and be refused.
        if (requested != null && stored != null
                && dayOf(requested, group).equals(groupClock.dayOf(group, stored))) {
            return;
        }
        requireNotPast(requested, group);
    }

    // What the caller sent, as the group's calendar reads it: the offset they sent says which
    // moment they meant, the group's zone which of its days that moment falls on.
    private LocalDate dayOf(OffsetDateTime requested, Group group) {
        return groupClock.dayOf(group,
                requested.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }
}
