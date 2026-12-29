package com.tasklean.api.domain.task;

import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DueDateRuleTest {

    // Midday, so "today" has hours either side of it: a rule comparing instants rather than dates
    // would pass the morning cases and fail the afternoon ones.
    private static final Instant NOW = Instant.parse("2026-11-25T12:00:00Z");

    private final DueDateRule rule = ruleAt(NOW);

    @Test
    void requireNotPast_yesterday_isRefused() {
        assertThatThrownBy(() -> rule.requireNotPast(utc("2026-11-24T23:59:00"), group("UTC")))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("cannot be in the past")
                .extracting(e -> ((InvalidRequestException) e).getCode())
                .isEqualTo(ErrorCodes.TASK_DUE_DATE_PAST);
    }

    @Test
    void requireNotPast_earlierToday_isAllowed() {
        // By date, not by instant: a task is there to be done on its day, so one due at 08:00 must
        // still be enterable that afternoon.
        assertThatCode(() -> rule.requireNotPast(utc("2026-11-25T08:00:00"), group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotPast_tomorrow_isAllowed() {
        assertThatCode(() -> rule.requireNotPast(utc("2026-11-26T00:00:00"), group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotPast_noDueDate_isAllowed() {
        // A one-off needs no due date at all, and an absent value is not a past one.
        assertThatCode(() -> rule.requireNotPast(null, group("UTC"))).doesNotThrowAnyException();
    }

    @Test
    void requireNotPast_theGroupsZoneDecides_notTheServers() {
        // 20:00 on the 25th in Auckland is 07:00 UTC, so UTC still calls it today and would allow
        // it - but Auckland is already on the 26th, and the group's calendar is the one that counts.
        assertThatThrownBy(() -> ruleAt(NOW).requireNotPast(
                OffsetDateTime.parse("2026-11-25T20:00:00+13:00"), group("Pacific/Auckland")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void requireNotPast_aTimeTheGroupsDayHasPassed_isRefusedEvenWhileStillTheCallersToday() {
        // 14:00 on the 25th in New York is the evening of the 25th in Ljubljana, where it is already
        // the 26th. Judged on the caller's own offset this passed, because their day had not turned.
        assertThatThrownBy(() -> ruleAt(Instant.parse("2026-11-26T01:00:00Z")).requireNotPast(
                OffsetDateTime.parse("2026-11-25T14:00:00-05:00"), group("Europe/Ljubljana")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void requireNotMovedIntoPast_theDateTheTaskAlreadyHad_isAllowed() {
        // The whole point of the looser edit rule: an overdue task has to stay renameable and
        // reassignable, and a round written off as missed keeps its anchor parked in the past.
        assertThatCode(() -> rule.requireNotMovedIntoPast(
                utc("2026-11-20T09:00:00"), LocalDateTime.parse("2026-11-20T09:00:00"),
                group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotMovedIntoPast_thatSameDayAtAnotherHour_isAllowed() {
        // Judged by date: a picker re-sending the stored day at its own midnight means the same
        // round, not a move onto a new one.
        assertThatCode(() -> rule.requireNotMovedIntoPast(
                utc("2026-11-20T00:00:00"), LocalDateTime.parse("2026-11-20T09:00:00"),
                group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotMovedIntoPast_itsOwnEveningDueDateSentBackFromWestOfTheGroup_isAllowed() {
        // 23:59 on the 20th at -08:00 is stored as 07:59 on the 21st. Both sides now read through
        // the group's zone, so a task's own date can no longer read as a move.
        assertThatCode(() -> rule.requireNotMovedIntoPast(
                OffsetDateTime.parse("2026-11-20T23:59:00-08:00"),
                LocalDateTime.parse("2026-11-21T07:59"), group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotMovedIntoPast_itsOwnAfterMidnightDueDateSentBackFromEastOfTheGroup_isAllowed() {
        // The same error the other way: 00:30 on the 20th at +01:00 is stored on the 19th.
        assertThatCode(() -> rule.requireNotMovedIntoPast(
                OffsetDateTime.parse("2026-11-20T00:30:00+01:00"),
                LocalDateTime.parse("2026-11-19T23:30"), group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotMovedIntoPast_aDayTheGroupReadsDifferently_isRefused() {
        // And it still bites once the day really differs, rather than passing everything within a
        // day of the stored value.
        assertThatThrownBy(() -> rule.requireNotMovedIntoPast(
                OffsetDateTime.parse("2026-11-19T23:59:00-08:00"),
                LocalDateTime.parse("2026-11-21T07:59"), group("UTC")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void requireNotMovedIntoPast_aDifferentPastDate_isRefused() {
        assertThatThrownBy(() -> rule.requireNotMovedIntoPast(
                utc("2026-11-19T09:00:00"), LocalDateTime.parse("2026-11-20T09:00:00"),
                group("UTC")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void requireNotMovedIntoPast_aPastDateMovedForward_isAllowed() {
        assertThatCode(() -> rule.requireNotMovedIntoPast(
                utc("2026-12-01T09:00:00"), LocalDateTime.parse("2026-11-20T09:00:00"),
                group("UTC")))
                .doesNotThrowAnyException();
    }

    @Test
    void requireNotMovedIntoPast_aPastDateOnATaskThatHadNone_isRefused() {
        // Nothing to have left unchanged, so this is a caller writing a late task from scratch.
        assertThatThrownBy(() -> rule.requireNotMovedIntoPast(
                utc("2026-11-20T09:00:00"), null, group("UTC")))
                .isInstanceOf(InvalidRequestException.class);
    }

    private static DueDateRule ruleAt(Instant now) {
        return new DueDateRule(new GroupClock(Clock.fixed(now, ZoneOffset.UTC)));
    }

    private static Group group(String zone) {
        return Group.builder().uid("grp-1").timeZone(zone).build();
    }

    private static OffsetDateTime utc(String local) {
        return LocalDateTime.parse(local).atOffset(ZoneOffset.UTC);
    }
}
