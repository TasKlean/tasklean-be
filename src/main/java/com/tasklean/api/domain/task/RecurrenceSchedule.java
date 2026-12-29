package com.tasklean.api.domain.task;

import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Map;

/**
 * When a recurring task is next due. Arithmetic over the task's own due date and the group's
 * calendar, so it needs no repository and every rule here is provable without a mock.
 *
 * <p>The due date is the schedule's only anchor: a weekly task recurs on whichever day its due
 * date falls on, which is why there is no day-of-week to store and nothing that can contradict it.
 * Monthly is the one type needing more than the date itself, because a short month would otherwise
 * move the schedule earlier for good.
 *
 * <p><strong>Every step is a step of the group's calendar, not of 24 hours.</strong> A stored due
 * date is a moment, and a local day is 23 or 25 hours twice a year, so adding a fixed period to the
 * moment used to lose a whole day of a daily task in spring and repeat one in autumn, and to move a
 * weekly task onto a different weekday for good.
 */
@Component
@RequiredArgsConstructor
public class RecurrenceSchedule {

    /** The one key {@link #anchorFor} writes and {@link #next} reads back. */
    private static final String DAY_OF_MONTH = "dayOfMonth";

    private final GroupClock groupClock;

    /**
     * The next due date one step on from the given one, a step being one day, week or month of the
     * group's own calendar.
     *
     * @param type    how often the task recurs; a one-off task has no next due date and must not
     *                reach here
     * @param pattern the task's stored recurrence pattern, or null if it has none
     * @param from    the due date to step on from
     * @param group   the group whose calendar the step is taken on
     * @return the following due date
     * @throws InvalidRequestException if the task declares a custom recurrence, which is not
     *                                 implemented
     */
    public LocalDateTime next(RecurrenceType type, Map<String, Object> pattern, LocalDateTime from,
                              Group group) {
        ZonedDateTime local = local(from, groupClock.zoneOf(group));
        return switch (type) {
            case DAILY -> utc(local.plusDays(1));
            case WEEKLY -> utc(local.plusWeeks(1));
            case MONTHLY -> utc(nextMonthly(pattern, local));
            case CUSTOM -> throw new InvalidRequestException("A custom recurrence is not supported yet");
        };
    }

    /**
     * The first due date after {@code notBefore}, stepping on from {@code from} a period at a time.
     *
     * <p>Counting from the due date rather than from {@code notBefore} is what keeps a schedule
     * fixed: a weekly Monday task completed on a Thursday is next due the following Monday, not
     * the following Thursday. Stepping repeatedly is what stops a long-neglected task being
     * recorded as due again the moment it is caught up on.
     *
     * @param type      how often the task recurs
     * @param pattern   the task's stored recurrence pattern, or null if it has none
     * @param from      the due date to step on from
     * @param notBefore the instant the answer must fall after, normally now
     * @param group     the group whose calendar the steps are taken on
     * @return the first due date after {@code notBefore}
     * @throws InvalidRequestException if the task declares a custom recurrence
     */
    public LocalDateTime rollForward(RecurrenceType type, Map<String, Object> pattern,
                                     LocalDateTime from, LocalDateTime notBefore, Group group) {
        LocalDateTime due = next(type, pattern, from, group);
        // Both sides are moments, so the cutoff needs no zone at all - only which day a due date
        // falls on does, and that question is settled inside each step.
        while (!due.isAfter(notBefore)) {
            LocalDateTime following = next(type, pattern, due, group);
            // Every step adds a whole period of the group's calendar and no zone shifts by a day,
            // so this cannot hold - but a step that stood still would spin here rather than fail.
            if (!following.isAfter(due)) {
                throw new IllegalStateException("Recurrence step did not advance from " + due);
            }
            due = following;
        }
        return due;
    }

    /**
     * The recurrence pattern to store for a task, derived from its first due date rather than sent
     * by a caller — so the pattern and the due date cannot disagree about when the task is due.
     *
     * @param type     how often the task recurs
     * @param firstDue the task's first due date
     * @param group    the group whose calendar names the day
     * @return the pattern to store, or null if the type needs none
     */
    public Map<String, Object> anchorFor(RecurrenceType type, LocalDateTime firstDue, Group group) {
        return switch (type) {
            // The day on the group's calendar, never the stored moment's: a task due late in a
            // zone behind UTC is stored on the next UTC day, so the 31st was recorded as the 1st.
            case MONTHLY -> Map.of(DAY_OF_MONTH,
                    local(firstDue, groupClock.zoneOf(group)).getDayOfMonth());
            // Daily and weekly need nothing: the due date already says which day. Custom is
            // refused by next(...) rather than anchored here.
            case DAILY, WEEKLY, CUSTOM -> null;
        };
    }

    private static ZonedDateTime nextMonthly(Map<String, Object> pattern, ZonedDateTime from) {
        // plusMonths clamps into a shorter month on its own, so the anchor day has to be put back
        // afterwards: without that, one February would hold a 31st task at the 28th ever after.
        ZonedDateTime month = from.plusMonths(1);
        int anchor = anchorDay(pattern, from);
        return month.withDayOfMonth(Math.min(anchor, month.toLocalDate().lengthOfMonth()));
    }

    // A task whose pattern never recorded an anchor keeps recurring on the day it is already due.
    private static int anchorDay(Map<String, Object> pattern, ZonedDateTime from) {
        Object stored = pattern == null ? null : pattern.get(DAY_OF_MONTH);
        // jsonb comes back as whichever Number the mapper chose, and a value outside a month's
        // range could only be a stored mistake, so it is read as a number and clamped.
        return stored instanceof Number day ? Math.clamp(day.intValue(), 1, 31) : from.getDayOfMonth();
    }

    // A stored due date is a naive UTC moment; every step here is taken on the group's calendar,
    // so each one reads it into that zone and writes the answer back as UTC.
    private static ZonedDateTime local(LocalDateTime utc, ZoneId zone) {
        return utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone);
    }

    private static LocalDateTime utc(ZonedDateTime local) {
        return local.withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
