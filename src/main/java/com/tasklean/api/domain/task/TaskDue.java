package com.tasklean.api.domain.task;

import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;

/**
 * What a task's due date means once the day and the time are stored apart: when its deadline passes,
 * and what an absent time of day stands for.
 *
 * <p>A null {@code dueTime} is "sometime that day", so the deadline is the end of the day rather
 * than any moment within it. That one rule decides both whether a task reads as overdue and whether
 * the sweep writes its round off, which is why it is stated here once instead of at each.
 */
@Component
@RequiredArgsConstructor
public class TaskDue {

    private final GroupClock groupClock;

    /**
     * Whether a due date has gone by, judged on a clock already read for the group.
     *
     * <p>Static and taking the reading rather than the group, so the response mapper can share this
     * one definition of late with the board's filter instead of keeping a second copy.
     *
     * @param dueDate  the day it is due, or null if it has no due date
     * @param dueTime  the time of day, or null for "sometime that day"
     * @param localNow what time it is now where the group is
     * @return true if the deadline has passed
     */
    public static boolean isPast(LocalDate dueDate, LocalTime dueTime, LocalDateTime localNow) {
        if (dueDate == null) {
            return false;
        }
        if (dueTime == null) {
            return dueDate.isBefore(localNow.toLocalDate());
        }
        return dueDate.atTime(dueTime).isBefore(localNow);
    }

    /**
     * The moment a due date's deadline passes, as a stored column holds it.
     *
     * <p>A day whose midnight the clocks skip resolves forward by the gap, so a boundary built from
     * this is a real instant every day of the year.
     *
     * @param group   the group whose clock the due date is written on
     * @param dueDate the day it is due
     * @param dueTime the time of day, or null for "sometime that day"
     * @return that moment, naive UTC
     */
    public LocalDateTime deadlineOf(Group group, LocalDate dueDate, LocalTime dueTime) {
        if (dueTime == null) {
            // The end of the day is the start of the next one, which GroupClock already resolves
            // past a skipped midnight.
            return groupClock.startOfDay(group, dueDate.plusDays(1));
        }
        return dueDate.atTime(dueTime)
                .atZone(groupClock.zoneOf(group))
                .withZoneSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();
    }
}
