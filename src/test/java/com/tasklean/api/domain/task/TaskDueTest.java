package com.tasklean.api.domain.task;

import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The one rule a missing time of day answers: a task due "sometime that day" is late once the day
 * has ended, and that answer has to be the same whether a board asks it or the sweep does.
 */
class TaskDueTest {

    private static final LocalDate DAY = LocalDate.parse("2026-11-20");
    private static final ZoneId HAVANA = ZoneId.of("America/Havana");
    private final TaskDue taskDue = new TaskDue(new GroupClock(Clock.systemUTC()));

    @Test
    void isPast_aTimeThatHasGoneBy_isLate() {
        assertThat(TaskDue.isPast(DAY, LocalTime.of(15, 0), DAY.atTime(15, 1))).isTrue();
    }

    @Test
    void isPast_aTimeStillAhead_isNotLate() {
        assertThat(TaskDue.isPast(DAY, LocalTime.of(15, 0), DAY.atTime(14, 59))).isFalse();
    }

    @Test
    void isPast_noTimeChosen_staysOnTimeAllDayAndIsLateTheNext() {
        // The whole point of the nullable time: a task due "sometime Friday" is not late at 09:01,
        // and the board, the recording guard and the sweep all have to agree on that.
        assertThat(TaskDue.isPast(DAY, null, DAY.atTime(23, 59))).isFalse();
        assertThat(TaskDue.isPast(DAY, null, DAY.plusDays(1).atStartOfDay())).isTrue();
    }

    @Test
    void isPast_noDueDate_isNeverLate() {
        assertThat(TaskDue.isPast(null, null, DAY.atTime(12, 0))).isFalse();
    }

    @Test
    void deadlineOf_aTimeOfDay_isThatMomentOnTheGroupsClock() {
        // 20:00 in Ljubljana is 19:00 UTC in November, and the stored side is always UTC.
        assertThat(taskDue.deadlineOf(group("Europe/Ljubljana"), DAY, LocalTime.of(20, 0)))
                .isEqualTo(LocalDateTime.parse("2026-11-20T19:00"));
    }

    @Test
    void deadlineOf_noTimeChosen_isTheEndOfThatDayWhereTheGroupIs() {
        // The end of a day is the start of the next one, so a task due "sometime Friday" in New
        // York is still outstanding until 05:00 UTC on the Saturday.
        assertThat(taskDue.deadlineOf(group("America/New_York"), DAY, null))
                .isEqualTo(LocalDateTime.parse("2026-11-21T05:00"));
    }

    @Test
    void deadlineOf_andIsPast_giveTheSameAnswer() {
        // Two readings of one rule, which is the reason they live in one class: a board calls a
        // task late exactly when the sweep would write its round off, grace aside.
        Group group = group("UTC");
        LocalTime time = LocalTime.of(15, 0);
        LocalDateTime deadline = taskDue.deadlineOf(group, DAY, time);

        assertThat(TaskDue.isPast(DAY, time, deadline.minusMinutes(1))).isFalse();
        assertThat(TaskDue.isPast(DAY, time, deadline.plusMinutes(1))).isTrue();
    }

    @Test
    void deadlineOf_aDayWhoseMidnightTheClocksSkip_takesItsFirstRealMoment() {
        // Havana's clocks jump from 00:00 to 01:00, so the day a dateless task ends on has no
        // midnight at all. Asserted by reading the answer back on that clock: 01:00 is the day's
        // first real moment, where a naive atTime(0, 0) would name an hour that never happened.
        LocalDateTime deadline =
                taskDue.deadlineOf(group("America/Havana"), LocalDate.parse("2026-03-07"), null);

        assertThat(deadline.atOffset(ZoneOffset.UTC).atZoneSameInstant(HAVANA).toLocalDateTime())
                .isEqualTo(LocalDateTime.parse("2026-03-08T01:00"));
    }

    private static Group group(String zone) {
        return Group.builder().idGroup(1L).uid("grp-1").timeZone(zone).build();
    }
}
