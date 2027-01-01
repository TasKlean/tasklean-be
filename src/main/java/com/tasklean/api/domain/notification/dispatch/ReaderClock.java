package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * The occurrence as one recipient should read it: a due date re-read on their own clock, so a
 * sender can print one knowing nothing about zones.
 *
 * <p>Only the channels get this. The in-app record keeps the due date as the group wrote it, which
 * a browser converts for itself and would convert twice if handed a local reading - whereas a
 * sender has no zone of its own worth trusting and one line in which to say when something is due.
 */
@Component
public class ReaderClock {

    /**
     * Re-reads a due date on the given zone, day and time together.
     *
     * <p>A due date with no time of day is left alone: it names which day the round was, not a
     * moment, and converting it would move a late-evening round onto the day after.
     *
     * @param context the occurrence as it was raised, its due date on the group's clock
     * @param zone    the zone the recipient reads times in, or null where none is known
     * @return the same occurrence with its due date on that zone, or unchanged where there is
     *         nothing to convert - and {@code dueZone} always names the clock it ends up on
     */
    public NotificationContext contextFor(NotificationContext context, ZoneId zone) {
        if (zone == null || context.dueTime() == null || context.dueZone() == null
                || zone.getId().equals(context.dueZone())) {
            return context;
        }
        ZonedDateTime read = context.dueDate()
                .atTime(context.dueTime())
                .atZone(ZoneId.of(context.dueZone()))
                .withZoneSameInstant(zone);
        // toBuilder rather than naming every field: one added to the context later would otherwise
        // be dropped from every channel message with nothing to show it had happened.
        return context.toBuilder()
                .dueDate(read.toLocalDate())
                .dueTime(read.toLocalTime())
                .dueZone(zone.getId())
                .build();
    }
}
