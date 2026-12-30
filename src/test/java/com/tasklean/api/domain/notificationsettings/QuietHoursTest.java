package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.domain.usersettings.UserSettings;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class QuietHoursTest {

    private static final ZoneId LJUBLJANA = ZoneId.of("Europe/Ljubljana");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    @Test
    void areOpen_noSettingsStored_isNotQuiet() {
        assertThat(at("2026-12-29T23:00:00Z").areOpen(null, LJUBLJANA)).isFalse();
    }

    @Test
    void areOpen_noWindowSet_isNotQuiet() {
        assertThat(at("2026-12-29T23:00:00Z").areOpen(new UserSettings(), LJUBLJANA)).isFalse();
    }

    @Test
    void areOpen_insideAnOrdinaryWindow_isQuiet() {
        // 10:00 UTC is 11:00 in Ljubljana, inside 09:00-17:00.
        assertThat(at("2026-12-29T10:00:00Z").areOpen(window(9, 17), LJUBLJANA)).isTrue();
    }

    @Test
    void areOpen_outsideAnOrdinaryWindow_isNotQuiet() {
        assertThat(at("2026-12-29T19:00:00Z").areOpen(window(9, 17), LJUBLJANA)).isFalse();
    }

    @Test
    void areOpen_exactlyAtTheStart_isQuiet() {
        // Half-open, like every range a caller hands us: the start belongs to the window.
        assertThat(at("2026-12-29T08:00:00Z").areOpen(window(9, 17), LJUBLJANA)).isTrue();
    }

    @Test
    void areOpen_exactlyAtTheEnd_isNotQuiet() {
        // ...and the end does not, so two adjacent windows could not both claim this minute.
        assertThat(at("2026-12-29T16:00:00Z").areOpen(window(9, 17), LJUBLJANA)).isFalse();
    }

    @Test
    void areOpen_lateEveningOfAWindowPastMidnight_isQuiet() {
        // 22:00-07:00 is the two ends of a day rather than its middle, so the plain between-test
        // would answer false for every minute of it.
        assertThat(at("2026-12-29T22:30:00Z").areOpen(window(22, 7), LJUBLJANA)).isTrue();
    }

    @Test
    void areOpen_earlyMorningOfAWindowPastMidnight_isQuiet() {
        assertThat(at("2026-12-29T04:00:00Z").areOpen(window(22, 7), LJUBLJANA)).isTrue();
    }

    @Test
    void areOpen_middayOfAWindowPastMidnight_isNotQuiet() {
        assertThat(at("2026-12-29T11:00:00Z").areOpen(window(22, 7), LJUBLJANA)).isFalse();
    }

    @Test
    void areOpen_theSameMoment_answersDifferentlyPerZone() {
        // The whole point of the phase: 23:00 UTC is midnight in Ljubljana and 18:00 in New York,
        // so one person's night is the other's evening and a server clock would silence the wrong one.
        QuietHours quietHours = at("2026-12-29T23:00:00Z");
        UserSettings nightly = window(22, 7);

        assertThat(quietHours.areOpen(nightly, LJUBLJANA)).isTrue();
        assertThat(quietHours.areOpen(nightly, NEW_YORK)).isFalse();
    }

    @Test
    void areOpen_aWindowStartingWhereItEnds_isReadAsNoWindow() {
        // Refused on the way in, so only a row predating that rule can hold one - read as no window
        // rather than as a silent round-the-clock blackout.
        UserSettings settings = new UserSettings();
        settings.setQuietHoursStart(LocalTime.of(22, 0));
        settings.setQuietHoursEnd(LocalTime.of(22, 0));

        assertThat(at("2026-12-29T23:00:00Z").areOpen(settings, LJUBLJANA)).isFalse();
    }

    private static QuietHours at(String instant) {
        return new QuietHours(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    private static UserSettings window(int startHour, int endHour) {
        UserSettings settings = new UserSettings();
        settings.setQuietHoursStart(LocalTime.of(startHour, 0));
        settings.setQuietHoursEnd(LocalTime.of(endHour, 0));
        return settings;
    }
}
