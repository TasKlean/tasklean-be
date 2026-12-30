package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * The occurrence as one recipient should read it: the moments in its context re-read on their own
 * clock, so a sender can print one without knowing anything about zones.
 *
 * <p>Only the channels get this. The in-app record keeps UTC, which a browser converts for itself
 * and would convert twice if it were handed a local reading - whereas a sender has no database, no
 * zone of its own worth trusting, and one line in which to say what time something is due.
 */
@Component
public class ReaderClock {

    /**
     * Re-reads the context's moments on the given zone.
     *
     * @param context the occurrence as it was raised, whose moments are naive UTC
     * @param zone    the zone the recipient reads times in, or null where none is known
     * @return the same occurrence read on that zone, or unchanged where there is no zone and no
     *         moment to read - so an unchanged context is still UTC, which is what an absent zone
     *         on the wire means
     */
    public NotificationContext contextFor(NotificationContext context, ZoneId zone) {
        if (zone == null || context.dueDate() == null) {
            return context;
        }
        // toBuilder rather than naming all sixteen fields: a field added to the context later would
        // otherwise be dropped from every channel message with nothing to show it had happened.
        return context.toBuilder()
                .dueDate(readOn(context.dueDate(), zone))
                .build();
    }

    private static LocalDateTime readOn(LocalDateTime utc, ZoneId zone) {
        return utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime();
    }
}
