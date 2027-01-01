package com.tasklean.api.domain.task;

import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DueDateRuleTest {

    // Midday, so "today" has hours either side of it and the zone cases below have somewhere to go.
    private static final Instant NOW = Instant.parse("2026-11-25T12:00:00Z");

    private final DueDateRule rule = ruleAt(NOW);

    @Test
    void requireNotPast_yesterday_isRefused() {
        assertThatThrownBy(() -> rule.requireNotPast(LocalDate.parse("2026-11-24"), group("UTC")))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("cannot be in the past")
                .extracting(e -> ((InvalidRequestException) e).getCode())
                .isEqualTo(ErrorCodes.TASK_DUE_DATE_PAST);
    }

    @Test
    void requireNotPast_today_isAllowed() {
        // A task is there to be done on its day, so today's date is never past however late in the
        // day it is - the same answer the sweep and the recording rules give.
        assertThatCode(() -> rule.requireNotPast(LocalDate.parse("2026-11-25"), group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotPast_tomorrow_isAllowed() {
        assertThatCode(() -> rule.requireNotPast(LocalDate.parse("2026-11-26"), group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotPast_noDueDate_isAllowed() {
        // A one-off needs no due date at all, and an absent value is not a past one.
        assertThatCode(() -> rule.requireNotPast(null, group("UTC"))).doesNotThrowAnyException();
    }

    @Test
    void requireNotPast_aheadOfTheServer_takesTheGroupsDay() {
        // Auckland is already on the 26th while the server is on the 25th, so a task dated the 25th
        // is yesterday there - and the group's calendar is the one that counts.
        assertThatThrownBy(() -> rule.requireNotPast(
                LocalDate.parse("2026-11-25"), group("Pacific/Auckland")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void requireNotPast_behindTheServer_takesTheGroupsDayToo() {
        // The same rule the other way: just after UTC midnight New York is still on the 25th, so a
        // task dated the 25th is today there even though the server has moved on.
        assertThatCode(() -> ruleAt(Instant.parse("2026-11-26T01:00:00Z")).requireNotPast(
                LocalDate.parse("2026-11-25"), group("America/New_York")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotMovedIntoPast_theDateTheTaskAlreadyHad_isAllowed() {
        // The whole point of the looser edit rule: an overdue task has to stay renameable and
        // reassignable, and a round written off as missed keeps its anchor parked in the past.
        assertThatCode(() -> rule.requireNotMovedIntoPast(
                LocalDate.parse("2026-11-20"), LocalDate.parse("2026-11-20"), group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotMovedIntoPast_aDifferentPastDate_isRefused() {
        assertThatThrownBy(() -> rule.requireNotMovedIntoPast(
                LocalDate.parse("2026-11-19"), LocalDate.parse("2026-11-20"), group("UTC")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void requireNotMovedIntoPast_aPastDateMovedForward_isAllowed() {
        assertThatCode(() -> rule.requireNotMovedIntoPast(
                LocalDate.parse("2026-12-01"), LocalDate.parse("2026-11-20"), group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotMovedIntoPast_aPastDateOnATaskThatHadNone_isRefused() {
        // Nothing to have left unchanged, so this is a caller writing a late task from scratch.
        assertThatThrownBy(() -> rule.requireNotMovedIntoPast(
                LocalDate.parse("2026-11-20"), null, group("UTC")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void requireTimeHasDate_aTimeWithNoDay_isRefused() {
        // Nothing to sit on, and the column forbids it: caught here it is a 400 naming the field
        // rather than a constraint violation.
        assertThatThrownBy(() -> rule.requireTimeHasDate(null, LocalTime.of(20, 0)))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("needs a due date");
    }

    @Test
    void requireTimeHasDate_aDayWithNoTime_isAllowed() {
        // "Sometime that day" is the whole reason the time is its own nullable column.
        assertThatCode(() -> rule.requireTimeHasDate(LocalDate.parse("2026-11-26"), null))
                .doesNotThrowAnyException();
    }

    private static DueDateRule ruleAt(Instant now) {
        return new DueDateRule(new GroupClock(Clock.fixed(now, ZoneOffset.UTC)));
    }

    private static Group group(String zone) {
        return Group.builder().uid("grp-1").timeZone(zone).build();
    }
}
