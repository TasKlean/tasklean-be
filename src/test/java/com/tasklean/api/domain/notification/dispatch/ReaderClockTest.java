package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.task.RecurrenceType;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ReaderClockTest {

    private static final ZoneId LJUBLJANA = ZoneId.of("Europe/Ljubljana");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final ZoneId AUCKLAND = ZoneId.of("Pacific/Auckland");

    private final ReaderClock readerClock = new ReaderClock();

    @Test
    void contextFor_aZoneBehindTheGroup_readsTheDueTimeBack() {
        NotificationContext read = readerClock.contextFor(due("2026-12-30", 20, 0), NEW_YORK);

        assertThat(read.dueDate()).isEqualTo(LocalDate.parse("2026-12-30"));
        assertThat(read.dueTime()).isEqualTo(LocalTime.of(14, 0));
        assertThat(read.dueZone()).isEqualTo("America/New_York");
    }

    @Test
    void contextFor_aZoneFarEnoughAhead_movesTheDueDateOntoTheNextDay() {
        // Correct, not a defect: 20:00 on the group's clock really is the following morning there,
        // which is the behaviour a reader abroad is meant to see. The day and the time move as one.
        NotificationContext read = readerClock.contextFor(due("2026-12-30", 20, 0), AUCKLAND);

        assertThat(read.dueDate()).isEqualTo(LocalDate.parse("2026-12-31"));
        assertThat(read.dueTime()).isEqualTo(LocalTime.of(8, 0));
    }

    @Test
    void contextFor_duesEitherSideOfTheClockChange_eachTakeTheirOwnOffset() {
        // The reason a zone travels rather than an offset: Ljubljana is an hour ahead of UTC in
        // December and two in July, so a reader in London sees 19:00 for one and 18:00 for the
        // other, where a stored offset could only suit one of them.
        ZoneId london = ZoneId.of("Europe/London");
        NotificationContext winter = readerClock.contextFor(due("2026-12-15", 20, 0), london);
        NotificationContext summer = readerClock.contextFor(due("2026-07-15", 20, 0), london);

        assertThat(winter.dueTime()).isEqualTo(LocalTime.of(19, 0));
        assertThat(summer.dueTime()).isEqualTo(LocalTime.of(19, 0));
    }

    @Test
    void contextFor_noTimeOfDay_isHandedBackUntouched() {
        // "Sometime that day" names which day the round was, not a moment, so converting it would
        // move a round in a far-off zone onto the day after and name the wrong one.
        NotificationContext dayOnly = NotificationContext.builder()
                .groupUid("grp-1")
                .dueDate(LocalDate.parse("2026-12-30"))
                .dueZone("Europe/Ljubljana")
                .build();

        assertThat(readerClock.contextFor(dayOnly, AUCKLAND)).isSameAs(dayOnly);
    }

    @Test
    void contextFor_nothingDated_isHandedBackUntouched() {
        NotificationContext undated = NotificationContext.builder().groupUid("grp-1").build();

        assertThat(readerClock.contextFor(undated, LJUBLJANA)).isSameAs(undated);
    }

    @Test
    void contextFor_noZoneKnown_isHandedBackUntouched() {
        // An account notice whose subject has never recorded one, and a group event is unchanged
        // for the same reason: dueZone still names the clock the due date is written on.
        NotificationContext context = due("2026-12-30", 20, 0);

        assertThat(readerClock.contextFor(context, null)).isSameAs(context);
    }

    @Test
    void contextFor_theReadersOwnZone_isHandedBackUntouched() {
        NotificationContext context = due("2026-12-30", 20, 0);

        assertThat(readerClock.contextFor(context, LJUBLJANA)).isSameAs(context);
    }

    @Test
    void contextFor_anyOtherField_survivesTheRewrite() {
        NotificationContext read = readerClock.contextFor(full(), NEW_YORK);

        // Built independently rather than from the original, so a field the rewrite dropped shows
        // up here instead of being compared against itself.
        assertThat(read).isEqualTo(NotificationContext.builder()
                .groupUid("grp-1").groupName("Apartment 4B")
                .actorMemberUid("gm-1").actorName("Ana")
                .taskUid("tsk-1").taskName("Take the bins out")
                .dueDate(LocalDate.parse("2026-12-30"))
                .dueTime(LocalTime.of(14, 0))
                .dueZone("America/New_York")
                .recurrenceType(RecurrenceType.WEEKLY)
                .targetMemberUid("gm-2").targetName("Bob")
                .stakeMemberUids(Set.of("gm-1", "gm-2"))
                .changedFields(List.of("dueDate"))
                .taskCount(3)
                .deviceName("Pixel 9")
                .ipAddress("203.0.113.7")
                .build());
    }

    private static NotificationContext due(String day, int hour, int minute) {
        return NotificationContext.builder()
                .groupUid("grp-1")
                .dueDate(LocalDate.parse(day))
                .dueTime(LocalTime.of(hour, minute))
                .dueZone("Europe/Ljubljana")
                .build();
    }

    private static NotificationContext full() {
        return NotificationContext.builder()
                .groupUid("grp-1").groupName("Apartment 4B")
                .actorMemberUid("gm-1").actorName("Ana")
                .taskUid("tsk-1").taskName("Take the bins out")
                .dueDate(LocalDate.parse("2026-12-30"))
                .dueTime(LocalTime.of(20, 0))
                .dueZone("Europe/Ljubljana")
                .recurrenceType(RecurrenceType.WEEKLY)
                .targetMemberUid("gm-2").targetName("Bob")
                .stakeMemberUids(Set.of("gm-1", "gm-2"))
                .changedFields(List.of("dueDate"))
                .taskCount(3)
                .deviceName("Pixel 9")
                .ipAddress("203.0.113.7")
                .build();
    }
}
