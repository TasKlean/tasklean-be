package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.task.RecurrenceType;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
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
    void contextFor_aZoneAheadOfUtc_readsTheDueDateForward() {
        NotificationContext read = readerClock.contextFor(dated("2026-12-30T19:00:00"), LJUBLJANA);

        assertThat(read.dueDate()).isEqualTo(LocalDateTime.parse("2026-12-30T20:00:00"));
    }

    @Test
    void contextFor_aZoneBehindUtc_readsTheDueDateBack() {
        NotificationContext read = readerClock.contextFor(dated("2026-12-30T19:00:00"), NEW_YORK);

        assertThat(read.dueDate()).isEqualTo(LocalDateTime.parse("2026-12-30T14:00:00"));
    }

    @Test
    void contextFor_aZoneFarEnoughAhead_movesTheDueDateOntoTheNextDay() {
        // Correct, not a defect: 20:00 on the group's clock really is the following morning there,
        // which is the behaviour a reader abroad is meant to see.
        NotificationContext read = readerClock.contextFor(dated("2026-12-30T19:00:00"), AUCKLAND);

        assertThat(read.dueDate()).isEqualTo(LocalDateTime.parse("2026-12-31T08:00:00"));
    }

    @Test
    void contextFor_momentsEitherSideOfTheClockChange_eachTakeTheirOwnOffset() {
        // The reason a zone travels rather than an offset: Ljubljana is an hour ahead in December
        // and two in July, so both of these read 20:00 where a stored offset could only suit one.
        NotificationContext winter = readerClock.contextFor(dated("2026-12-15T19:00:00"), LJUBLJANA);
        NotificationContext summer = readerClock.contextFor(dated("2026-07-15T18:00:00"), LJUBLJANA);

        assertThat(winter.dueDate()).isEqualTo(LocalDateTime.parse("2026-12-15T20:00:00"));
        assertThat(summer.dueDate()).isEqualTo(LocalDateTime.parse("2026-07-15T20:00:00"));
    }

    @Test
    void contextFor_nothingDated_isHandedBackUntouched() {
        NotificationContext undated = NotificationContext.builder().groupUid("grp-1").build();

        assertThat(readerClock.contextFor(undated, LJUBLJANA)).isSameAs(undated);
    }

    @Test
    void contextFor_noZoneKnown_isHandedBackUntouched() {
        // An account notice whose subject has never recorded one. Unchanged means still UTC, which
        // is what an absent timeZone on the wire says.
        NotificationContext context = dated("2026-12-30T19:00:00");

        assertThat(readerClock.contextFor(context, null)).isSameAs(context);
    }

    @Test
    void contextFor_anyOtherField_survivesTheRewrite() {
        NotificationContext read = readerClock.contextFor(full(), LJUBLJANA);

        // Built independently rather than from the original, so a field the rewrite dropped shows
        // up here instead of being compared against itself.
        assertThat(read).isEqualTo(NotificationContext.builder()
                .groupUid("grp-1").groupName("Apartment 4B")
                .actorMemberUid("gm-1").actorName("Ana")
                .taskUid("tsk-1").taskName("Take the bins out")
                .dueDate(LocalDateTime.parse("2026-12-30T20:00:00"))
                .recurrenceType(RecurrenceType.WEEKLY)
                .targetMemberUid("gm-2").targetName("Bob")
                .stakeMemberUids(Set.of("gm-1", "gm-2"))
                .changedFields(List.of("dueDate"))
                .taskCount(3)
                .deviceName("Pixel 9")
                .ipAddress("203.0.113.7")
                .build());
    }

    private static NotificationContext dated(String dueDateUtc) {
        return NotificationContext.builder()
                .groupUid("grp-1")
                .dueDate(LocalDateTime.parse(dueDateUtc))
                .build();
    }

    private static NotificationContext full() {
        return NotificationContext.builder()
                .groupUid("grp-1").groupName("Apartment 4B")
                .actorMemberUid("gm-1").actorName("Ana")
                .taskUid("tsk-1").taskName("Take the bins out")
                .dueDate(LocalDateTime.parse("2026-12-30T19:00:00"))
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
