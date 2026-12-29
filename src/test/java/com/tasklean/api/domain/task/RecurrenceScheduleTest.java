package com.tasklean.api.domain.task;

import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RecurrenceScheduleTest {

    // Real rather than mocked: zoneOf reads no clock, so the zone arithmetic below stays genuine.
    private final RecurrenceSchedule schedule =
            new RecurrenceSchedule(new GroupClock(Clock.systemUTC()));

    // In UTC every step is a plain period, so the cases below read exactly as they did before the
    // arithmetic moved into the group's calendar - which is what shows this is a narrowing.
    private static final Group UTC = group("UTC");
    private static final Group LJUBLJANA = group("Europe/Ljubljana");
    private static final Group NEW_YORK = group("America/New_York");

    private static Group group(String zone) {
        return Group.builder().idGroup(1L).uid("grp-1").timeZone(zone).build();
    }

    private static Map<String, Object> onDay(int dayOfMonth) {
        return Map.of("dayOfMonth", dayOfMonth);
    }

    @Test
    void next_daily_movesOnADay() {
        assertThat(schedule.next(RecurrenceType.DAILY, null, LocalDateTime.parse("2026-11-19T08:00"), UTC))
                .isEqualTo(LocalDateTime.parse("2026-11-20T08:00"));
    }

    @Test
    void next_weekly_movesOnAWeek() {
        assertThat(schedule.next(RecurrenceType.WEEKLY, null, LocalDateTime.parse("2026-11-19T08:00"), UTC))
                .isEqualTo(LocalDateTime.parse("2026-11-26T08:00"));
    }

    @Test
    void next_weekly_staysOnTheSameWeekday() {
        LocalDateTime from = LocalDateTime.parse("2026-11-19T08:00");

        LocalDateTime due = schedule.next(RecurrenceType.WEEKLY, null, from, UTC);

        // The weekly rule exists so nobody has to store a day-of-week that could drift from it.
        assertThat(due.getDayOfWeek()).isEqualTo(from.getDayOfWeek());
    }

    @Test
    void next_preservesTimeOfDay() {
        assertThat(schedule.next(RecurrenceType.DAILY, null, LocalDateTime.parse("2026-11-19T06:45:30"), UTC))
                .isEqualTo(LocalDateTime.parse("2026-11-20T06:45:30"));
    }

    @Test
    void next_monthly_keepsTheDayOfMonth() {
        assertThat(schedule.next(RecurrenceType.MONTHLY, onDay(15), LocalDateTime.parse("2026-03-15T09:00"), UTC))
                .isEqualTo(LocalDateTime.parse("2026-04-15T09:00"));
    }

    @Test
    void next_monthly_shortMonth_clampsToItsLastDay() {
        assertThat(schedule.next(RecurrenceType.MONTHLY, onDay(31), LocalDateTime.parse("2026-01-31T09:00"), UTC))
                .isEqualTo(LocalDateTime.parse("2026-02-28T09:00"));
    }

    @Test
    void next_monthly_afterAClamp_returnsToTheAnchorDay() {
        // The reason the anchor is stored at all: stepping on from the clamped date alone would
        // hold the task at the 28th for every month after this one.
        assertThat(schedule.next(RecurrenceType.MONTHLY, onDay(31), LocalDateTime.parse("2026-02-28T09:00"), UTC))
                .isEqualTo(LocalDateTime.parse("2026-03-31T09:00"));
    }

    @Test
    void next_monthly_leapFebruary_usesThe29th() {
        assertThat(schedule.next(RecurrenceType.MONTHLY, onDay(29), LocalDateTime.parse("2028-01-29T09:00"), UTC))
                .isEqualTo(LocalDateTime.parse("2028-02-29T09:00"));
    }

    @Test
    void next_monthly_noAnchorRecorded_keepsTheDayItIsDueOn() {
        assertThat(schedule.next(RecurrenceType.MONTHLY, null, LocalDateTime.parse("2026-03-09T09:00"), UTC))
                .isEqualTo(LocalDateTime.parse("2026-04-09T09:00"));
    }

    @Test
    void next_monthly_anchorBeyondAnyMonth_isClampedIntoIt() {
        assertThat(schedule.next(RecurrenceType.MONTHLY, onDay(99), LocalDateTime.parse("2026-03-15T09:00"), UTC))
                .isEqualTo(LocalDateTime.parse("2026-04-30T09:00"));
    }

    @Test
    void next_custom_isRefused() {
        assertThatThrownBy(() ->
                schedule.next(RecurrenceType.CUSTOM, null, LocalDateTime.parse("2026-11-19T08:00"), UTC))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rollForward_oneStepClearsTheCutoff_takesIt() {
        LocalDateTime due = schedule.rollForward(RecurrenceType.DAILY, null,
                LocalDateTime.parse("2026-11-19T08:00"), LocalDateTime.parse("2026-11-19T12:00"), UTC);

        assertThat(due).isEqualTo(LocalDateTime.parse("2026-11-20T08:00"));
    }

    @Test
    void rollForward_longNeglected_landsJustPastTheCutoffRatherThanOnIt() {
        // Ten days of a daily chore nobody did: the answer is the next real due date, keeping its
        // time of day, not the moment it was finally caught up on.
        LocalDateTime due = schedule.rollForward(RecurrenceType.DAILY, null,
                LocalDateTime.parse("2026-11-09T07:00"), LocalDateTime.parse("2026-11-19T12:00"), UTC);

        assertThat(due).isEqualTo(LocalDateTime.parse("2026-11-20T07:00"));
    }

    @Test
    void rollForward_countsFromTheDueDateNotTheCutoff() {
        LocalDateTime from = LocalDateTime.parse("2026-11-02T08:00");

        LocalDateTime due = schedule.rollForward(RecurrenceType.WEEKLY, null,
                from, LocalDateTime.parse("2026-11-19T12:00"), UTC);

        // Three weeks on, and still the same weekday - a schedule counted from the cutoff would
        // have moved the chore to whichever day it was caught up on.
        assertThat(due).isEqualTo(LocalDateTime.parse("2026-11-23T08:00"));
        assertThat(due.getDayOfWeek()).isEqualTo(from.getDayOfWeek());
    }

    @Test
    void rollForward_monthly_skipsPastEveryMissedMonth() {
        LocalDateTime due = schedule.rollForward(RecurrenceType.MONTHLY, onDay(31),
                LocalDateTime.parse("2025-12-31T09:00"), LocalDateTime.parse("2026-03-15T00:00"), UTC);

        assertThat(due).isEqualTo(LocalDateTime.parse("2026-03-31T09:00"));
    }

    @Test
    void anchorFor_monthly_recordsTheFirstDueDay() {
        assertThat(schedule.anchorFor(RecurrenceType.MONTHLY, LocalDateTime.parse("2026-01-31T09:00"), UTC))
                .containsExactly(Map.entry("dayOfMonth", 31));
    }

    @Test
    void anchorFor_dailyAndWeekly_recordNothing() {
        LocalDateTime firstDue = LocalDateTime.parse("2026-01-31T09:00");

        assertThat(schedule.anchorFor(RecurrenceType.DAILY, firstDue, UTC)).isNull();
        assertThat(schedule.anchorFor(RecurrenceType.WEEKLY, firstDue, UTC)).isNull();
    }

    @Test
    void next_daily_acrossSpringForward_keepsItsTimeOfDay() {
        // Ljubljana loses 02:00-03:00 on 29 March 2026. Adding 24 hours to the stored moment put
        // this task at 00:59 on the 30th, so the 29th got no round at all.
        LocalDateTime dueOn28th = LocalDateTime.parse("2026-03-28T22:59");

        LocalDateTime next = schedule.next(RecurrenceType.DAILY, null, dueOn28th, LJUBLJANA);

        assertThat(next).isEqualTo(LocalDateTime.parse("2026-03-29T21:59"));
        assertThat(localIn(next, LJUBLJANA)).isEqualTo("2026-03-29T23:59");
    }

    @Test
    void next_daily_acrossFallBack_keepsItsTimeOfDay() {
        // The mirror: Ljubljana repeats 02:00-03:00 on 25 October 2026. Adding 24 hours landed on
        // the 25th a second time, lost the 26th, and left the task at 23:30 for ever after.
        LocalDateTime dueOn25th = LocalDateTime.parse("2026-10-24T22:30");

        LocalDateTime next = schedule.next(RecurrenceType.DAILY, null, dueOn25th, LJUBLJANA);

        assertThat(next).isEqualTo(LocalDateTime.parse("2026-10-25T23:30"));
        assertThat(localIn(next, LJUBLJANA)).isEqualTo("2026-10-26T00:30");
    }

    @Test
    void next_weekly_acrossSpringForward_staysOnTheSameWeekday() {
        // The rule the component documents: a weekly task recurs on whichever day it is due. Adding
        // 168 hours moved this Saturday task to Sunday 00:59 and left it there.
        LocalDateTime saturday = LocalDateTime.parse("2026-03-28T22:59");

        LocalDateTime next = schedule.next(RecurrenceType.WEEKLY, null, saturday, LJUBLJANA);

        assertThat(localIn(next, LJUBLJANA)).isEqualTo("2026-04-04T23:59");
        assertThat(next.atOffset(ZoneOffset.UTC).atZoneSameInstant(zoneOf(LJUBLJANA)).getDayOfWeek())
                .isEqualTo(DayOfWeek.SATURDAY);
    }

    @Test
    void next_daily_dueInTheHourTheClocksSkip_resolvesForward() {
        // The one corner left: 02:30 does not exist on 29 March, so it resolves to 03:30 - and the
        // next step counts from there, so the task keeps the new time. Accepted, not handled.
        LocalDateTime dueAt0230 = LocalDateTime.parse("2026-03-28T01:30");

        LocalDateTime next = schedule.next(RecurrenceType.DAILY, null, dueAt0230, LJUBLJANA);

        assertThat(localIn(next, LJUBLJANA)).isEqualTo("2026-03-29T03:30");
    }

    @Test
    void anchorFor_monthly_dueLateInAZoneBehindUtc_recordsTheLocalDay() {
        // 31 January 23:59 in New York is stored as 1 February 04:59, so the day read off the
        // stored moment was the 1st - the task silently recurred a month off the date chosen.
        LocalDateTime lastOfJanuary = LocalDateTime.parse("2026-02-01T04:59");

        assertThat(schedule.anchorFor(RecurrenceType.MONTHLY, lastOfJanuary, NEW_YORK))
                .containsExactly(Map.entry("dayOfMonth", 31));
    }

    @Test
    void next_monthly_inAZoneBehindUtc_staysOnTheLocalDayOfMonth() {
        // Stepping that same task on: the UTC date says the 1st, the group's calendar says the
        // 31st, and only the second gives a schedule that stays on the end of the month.
        LocalDateTime februaryRound = LocalDateTime.parse("2026-03-01T04:59");

        LocalDateTime next = schedule.next(RecurrenceType.MONTHLY, onDay(31), februaryRound, NEW_YORK);

        assertThat(localIn(next, NEW_YORK)).isEqualTo("2026-03-31T23:59");
    }

    private static ZoneId zoneOf(Group group) {
        return ZoneId.of(group.getTimeZone());
    }

    // What the task reads as on the group's own calendar, which is the whole point of every case
    // above - the stored moment alone cannot say whether a day was lost.
    private static String localIn(LocalDateTime utc, Group group) {
        return utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zoneOf(group)).toLocalDateTime().toString();
    }
}
