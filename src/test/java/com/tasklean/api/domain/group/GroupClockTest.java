package com.tasklean.api.domain.group;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GroupClockTest {

    private static final Instant MIDDAY = Instant.parse("2026-11-25T12:00:00Z");

    @Test
    void today_groupAheadOfUtc_isAlreadyTomorrow() {
        assertThat(clockAt(MIDDAY).today(group("Pacific/Auckland")))
                .isEqualTo(LocalDate.parse("2026-11-26"));
    }

    @Test
    void today_groupBehindUtc_isStillYesterday() {
        assertThat(clockAt(Instant.parse("2026-11-25T02:00:00Z")).today(group("America/New_York")))
                .isEqualTo(LocalDate.parse("2026-11-24"));
    }

    @Test
    void dayOf_aStoredMoment_isReadWhereTheGroupIs() {
        // 23:00 UTC is already the next day in Ljubljana, which is the whole reason a rule about
        // which day a round belongs to cannot read the stored value's own date.
        assertThat(clockAt(MIDDAY).dayOf(group("Europe/Ljubljana"),
                LocalDateTime.parse("2026-11-25T23:00")))
                .isEqualTo(LocalDate.parse("2026-11-26"));
    }

    @Test
    void startOfDay_ordinaryDay_isLocalMidnight() {
        assertThat(clockAt(MIDDAY).startOfDay(group("Europe/Ljubljana"),
                LocalDate.parse("2026-11-25")))
                .isEqualTo(LocalDateTime.parse("2026-11-24T23:00"));
    }

    @Test
    void startOfDay_dayWhoseMidnightIsSkipped_isItsFirstRealInstant() {
        // Santiago jumps 00:00 to 01:00 on 6 September, so that day has no midnight. A boundary
        // built by hand would name an instant that never happened and miss the rows either side.
        assertThat(clockAt(MIDDAY).startOfDay(group("America/Santiago"),
                LocalDate.parse("2026-09-06")))
                .isEqualTo(LocalDateTime.parse("2026-09-06T04:00"));
    }

    @Test
    void zoneOf_groupWithNoZone_throwsRatherThanAssumingUtc() {
        // Defaulting here would restore, silently, the one-calendar-for-everybody behaviour the
        // column exists to replace.
        assertThatThrownBy(() -> clockAt(MIDDAY).today(group(null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no time zone");
    }

    private static GroupClock clockAt(Instant now) {
        return new GroupClock(Clock.fixed(now, ZoneOffset.UTC));
    }

    private static Group group(String zone) {
        return Group.builder().uid("grp-1").timeZone(zone).build();
    }
}
