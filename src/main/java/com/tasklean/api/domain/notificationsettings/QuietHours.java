package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.domain.usersettings.UserSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;

/**
 * Whether somebody's quiet hours are open at this moment. Its own component because the question is
 * a pure one over a window, a zone and the clock, and the dispatcher around it deals in rosters.
 *
 * <p>A window is a stretch of somebody's <em>local</em> day, so it can only be answered in the zone
 * they read times in: "quiet from 22:00" is 22:00 where they are, and a server reading its own
 * clock would silence the wrong people by however far they live from UTC.
 */
@Component
@RequiredArgsConstructor
public class QuietHours {

    private final Clock clock;

    /**
     * Whether the account's quiet window is open right now, read on the given zone.
     *
     * <p>Half-open, like every other range a caller gives us: a window of 22:00 to 07:00 is quiet
     * at exactly 22:00 and no longer quiet at exactly 07:00.
     *
     * @param settings the recipient's account settings, or null if they have never stored any
     * @param zone     the zone the window is a window of
     * @return true if notifications to this recipient should be kept quiet
     */
    public boolean areOpen(UserSettings settings, ZoneId zone) {
        if (settings == null) {
            return false;
        }
        LocalTime start = settings.getQuietHoursStart();
        LocalTime end = settings.getQuietHoursEnd();
        // Half a window says nothing, and the service refuses to store one anyway.
        if (start == null || end == null) {
            return false;
        }
        // A window that starts where it ends is refused on the way in, so this can only be a row
        // predating that rule - read as no window rather than as a silent round-the-clock blackout.
        if (start.equals(end)) {
            return false;
        }
        LocalTime now = LocalTime.now(clock.withZone(zone));
        return start.isBefore(end)
                ? !now.isBefore(start) && now.isBefore(end)
                // Past midnight, so the window is the two ends of the day rather than its middle.
                : !now.isBefore(start) || now.isBefore(end);
    }
}
