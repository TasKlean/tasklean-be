package com.tasklean.api.domain.group;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * What day it is for one group. Every rule a household answers together - which local day a round
 * belongs to, when a repeating task comes round again, which week the share covers - takes its
 * calendar from here rather than from the server's own.
 *
 * <p>Stored moments are naive UTC, so each answer is a conversion rather than a lookup: the zone
 * lives on the group and nowhere else.
 */
@Component
@RequiredArgsConstructor
public class GroupClock {

    private final Clock clock;

    /**
     * The group's own zone.
     *
     * @param group the group
     * @return its zone
     * @throws IllegalStateException if the group carries no zone, which the column forbids
     */
    public ZoneId zoneOf(Group group) {
        String zone = group.getTimeZone();
        // NOT NULL since V46, so only an entity built by hand can arrive without one - and
        // defaulting to UTC here would quietly restore the very behaviour the column replaced.
        if (zone == null) {
            throw new IllegalStateException("Group " + group.getUid() + " carries no time zone");
        }
        return ZoneId.of(zone);
    }

    /**
     * What day it is where the group is.
     *
     * @param group the group
     * @return its local date
     */
    public LocalDate today(Group group) {
        return nowAt(group).toLocalDate();
    }

    /**
     * What time it is where the group is, ready to compare against a due date written on its clock.
     *
     * @param group the group
     * @return its local date and time
     */
    public LocalDateTime nowAt(Group group) {
        return LocalDateTime.ofInstant(clock.instant(), zoneOf(group));
    }

    /**
     * Which of the group's local days a stored moment falls on.
     *
     * @param group       the group
     * @param utcInstant  a stored moment, naive UTC as every column holds it
     * @return the local date it falls on where the group is
     */
    public LocalDate dayOf(Group group, LocalDateTime utcInstant) {
        return utcInstant.atOffset(ZoneOffset.UTC).atZoneSameInstant(zoneOf(group)).toLocalDate();
    }

    /**
     * The moment one of the group's local days begins, ready to compare against a stored column.
     *
     * <p>Where a zone skips midnight on a clock-change day this is that day's first real instant
     * rather than 00:00, which is what makes a boundary built from it exact every day of the year.
     *
     * @param group    the group
     * @param localDay the local date
     * @return the first moment of that day, naive UTC
     */
    public LocalDateTime startOfDay(Group group, LocalDate localDay) {
        return localDay.atStartOfDay(zoneOf(group))
                .withZoneSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();
    }
}
