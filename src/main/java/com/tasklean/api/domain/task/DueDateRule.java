package com.tasklean.api.domain.task;

import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;

/**
 * Whether a due date a caller sent may be stored. A task is scheduled forwards, so a new one cannot
 * already be late - but an edit carries the whole task, so it must not refuse one that is.
 *
 * <p>Judged by calendar date on the <em>group's</em> clock, which is the clock a due date is written
 * on and every other rule about it answers from. A task due earlier today is not past: it has all
 * day, which is the same answer the sweep and the recording rules give.
 */
@Component
@RequiredArgsConstructor
public class DueDateRule {

    private final GroupClock groupClock;

    /**
     * Refuses a time of day with no day to sit on, which says nothing and which the column forbids.
     *
     * @param dueDate the day the caller sent, or null if they sent none
     * @param dueTime the time of day they sent, or null if they sent none
     * @throws InvalidRequestException if a time was sent without a date
     */
    public void requireTimeHasDate(LocalDate dueDate, LocalTime dueTime) {
        if (dueTime != null && dueDate == null) {
            throw new InvalidRequestException("A due time needs a due date");
        }
    }

    /**
     * Refuses a due date that has already gone by, for a task being created.
     *
     * @param requested the due date the caller sent, or null if they sent none
     * @param group     the group the task belongs to, whose clock says what day it is
     * @throws InvalidRequestException if it falls before the group's today
     */
    public void requireNotPast(LocalDate requested, Group group) {
        if (requested != null && requested.isBefore(groupClock.today(group))) {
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
    public void requireNotMovedIntoPast(LocalDate requested, LocalDate stored, Group group) {
        if (requested != null && requested.equals(stored)) {
            return;
        }
        requireNotPast(requested, group);
    }
}
