package com.tasklean.api.domain.task;

import com.tasklean.api.common.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RecurrenceScheduleTest {

    // No clock and no zone: a due date is a day, so every step here is calendar arithmetic and
    // nothing about where the group is can change the answer.
    private final RecurrenceSchedule schedule = new RecurrenceSchedule();

    private static Map<String, Object> onDay(int dayOfMonth) {
        return Map.of("dayOfMonth", dayOfMonth);
    }

    @Test
    void next_daily_movesOnADay() {
        assertThat(schedule.next(RecurrenceType.DAILY, null, LocalDate.parse("2026-11-19")))
                .isEqualTo(LocalDate.parse("2026-11-20"));
    }

    @Test
    void next_weekly_movesOnAWeek() {
        assertThat(schedule.next(RecurrenceType.WEEKLY, null, LocalDate.parse("2026-11-19")))
                .isEqualTo(LocalDate.parse("2026-11-26"));
    }

    @Test
    void next_weekly_staysOnTheSameWeekday() {
        // The one promise the component's design rests on: there is no day-of-week stored, so the
        // due date itself is the only thing saying which day a weekly task falls on.
        LocalDate from = LocalDate.parse("2026-11-19");

        assertThat(schedule.next(RecurrenceType.WEEKLY, null, from).getDayOfWeek())
                .isEqualTo(from.getDayOfWeek());
    }

    @Test
    void next_monthly_keepsTheDayOfMonth() {
        assertThat(schedule.next(RecurrenceType.MONTHLY, onDay(19), LocalDate.parse("2026-11-19")))
                .isEqualTo(LocalDate.parse("2026-12-19"));
    }

    @Test
    void next_monthly_shortMonth_clampsToItsLastDay() {
        assertThat(schedule.next(RecurrenceType.MONTHLY, onDay(31), LocalDate.parse("2026-01-31")))
                .isEqualTo(LocalDate.parse("2026-02-28"));
    }

    @Test
    void next_monthly_afterAClamp_returnsToTheAnchorDay() {
        // Why the anchor is stored at all: without it one February would hold a 31st task at the
        // 28th ever after.
        assertThat(schedule.next(RecurrenceType.MONTHLY, onDay(31), LocalDate.parse("2026-02-28")))
                .isEqualTo(LocalDate.parse("2026-03-31"));
    }

    @Test
    void next_monthly_leapFebruary_usesThe29th() {
        assertThat(schedule.next(RecurrenceType.MONTHLY, onDay(31), LocalDate.parse("2028-01-31")))
                .isEqualTo(LocalDate.parse("2028-02-29"));
    }

    @Test
    void next_monthly_noAnchorRecorded_keepsTheDayItIsDueOn() {
        assertThat(schedule.next(RecurrenceType.MONTHLY, null, LocalDate.parse("2026-11-19")))
                .isEqualTo(LocalDate.parse("2026-12-19"));
    }

    @Test
    void next_monthly_anchorBeyondAnyMonth_isClampedIntoIt() {
        assertThat(schedule.next(RecurrenceType.MONTHLY, onDay(99), LocalDate.parse("2026-11-19")))
                .isEqualTo(LocalDate.parse("2026-12-31"));
    }

    @Test
    void next_custom_isRefused() {
        assertThatThrownBy(() ->
                schedule.next(RecurrenceType.CUSTOM, null, LocalDate.parse("2026-11-19")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void next_everyType_isUntouchedByAClockChange() {
        // The defect that drove V46 cannot arise here at all. A local day is 23 or 25 hours twice a
        // year, which is what used to cost a daily task a whole day each spring and move a weekly
        // one onto a different weekday for good - but a date has no hours to lose, so the step
        // across a changeover is the same as any other.
        LocalDate beforeSpringForward = LocalDate.parse("2026-03-28");
        LocalDate beforeFallBack = LocalDate.parse("2026-10-24");

        assertThat(schedule.next(RecurrenceType.DAILY, null, beforeSpringForward))
                .isEqualTo(LocalDate.parse("2026-03-29"));
        assertThat(schedule.next(RecurrenceType.DAILY, null, beforeFallBack))
                .isEqualTo(LocalDate.parse("2026-10-25"));
        assertThat(schedule.next(RecurrenceType.WEEKLY, null, beforeSpringForward).getDayOfWeek())
                .isEqualTo(beforeSpringForward.getDayOfWeek());
    }

    @Test
    void rollForward_oneStepClearsTheCutoff_takesIt() {
        LocalDate due = schedule.rollForward(RecurrenceType.DAILY, null,
                LocalDate.parse("2026-11-19"), LocalDate.parse("2026-11-19"));

        assertThat(due).isEqualTo(LocalDate.parse("2026-11-20"));
    }

    @Test
    void rollForward_longNeglected_landsJustPastTheCutoffRatherThanOnIt() {
        // Ten days of a daily task nobody did: the answer is the next real due date, not the day it
        // was finally caught up on.
        LocalDate due = schedule.rollForward(RecurrenceType.DAILY, null,
                LocalDate.parse("2026-11-09"), LocalDate.parse("2026-11-19"));

        assertThat(due).isEqualTo(LocalDate.parse("2026-11-20"));
    }

    @Test
    void rollForward_countsFromTheDueDateNotTheCutoff() {
        LocalDate from = LocalDate.parse("2026-11-02");

        LocalDate due = schedule.rollForward(RecurrenceType.WEEKLY, null,
                from, LocalDate.parse("2026-11-19"));

        // Three weeks on, and still the same weekday - a schedule counted from the cutoff would
        // have moved the task to whichever day it was caught up on.
        assertThat(due).isEqualTo(LocalDate.parse("2026-11-23"));
        assertThat(due.getDayOfWeek()).isEqualTo(from.getDayOfWeek());
    }

    @Test
    void rollForward_monthly_skipsPastEveryMissedMonth() {
        LocalDate due = schedule.rollForward(RecurrenceType.MONTHLY, onDay(31),
                LocalDate.parse("2025-12-31"), LocalDate.parse("2026-03-15"));

        assertThat(due).isEqualTo(LocalDate.parse("2026-03-31"));
    }

    @Test
    void anchorFor_monthly_recordsTheFirstDueDay() {
        // The day somebody picked, with nothing between it and the stored value: a due date is no
        // longer a moment, so there is no conversion left to record the 1st for the 31st.
        assertThat(schedule.anchorFor(RecurrenceType.MONTHLY, LocalDate.parse("2026-01-31")))
                .containsExactly(Map.entry("dayOfMonth", 31));
    }

    @Test
    void anchorFor_dailyAndWeekly_recordNothing() {
        LocalDate firstDue = LocalDate.parse("2026-01-31");

        assertThat(schedule.anchorFor(RecurrenceType.DAILY, firstDue)).isNull();
        assertThat(schedule.anchorFor(RecurrenceType.WEEKLY, firstDue)).isNull();
    }
}
