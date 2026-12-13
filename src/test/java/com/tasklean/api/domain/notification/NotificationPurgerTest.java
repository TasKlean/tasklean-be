package com.tasklean.api.domain.notification;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Limit;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Retention: one flat window, read or unread, worked through a batch at a time so the table has an
 * upper size that does not depend on how anybody uses the app.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationPurgerTest {

    @Mock
    private NotificationRepository notificationRepository;
    @Mock
    private PlatformTransactionManager transactionManager;
    @Spy
    private Clock clock = Clock.systemUTC();

    private NotificationPurger notificationPurger;

    @BeforeEach
    void setUp() {
        notificationPurger =
                new NotificationPurger(notificationRepository, clock, transactionManager);
        ReflectionTestUtils.setField(notificationPurger, "retention", Period.ofDays(30));
        ReflectionTestUtils.setField(notificationPurger, "batch", 500);
    }

    private static List<Long> ids(int count) {
        return LongStream.rangeClosed(1, count).boxed().toList();
    }

    @Test
    void purgeExpired_nothingExpired_removesNothing() {
        when(notificationRepository.findExpiredIds(any(), any(Limit.class))).thenReturn(List.of());

        notificationPurger.purgeExpired();

        verify(notificationRepository, never()).deleteByIds(anyList());
    }

    @Test
    void purgeExpired_somethingExpired_removesIt() {
        when(notificationRepository.findExpiredIds(any(), any(Limit.class)))
                .thenReturn(ids(3)).thenReturn(List.of());
        when(notificationRepository.deleteByIds(ids(3))).thenReturn(3);

        notificationPurger.purgeExpired();

        // A hard delete, the one outside task_tag: soft-deleting would move rows between buckets
        // and reclaim nothing, which is what retention is for.
        verify(notificationRepository).deleteByIds(ids(3));
    }

    @Test
    void purgeExpired_aFullBatch_comesBackForTheNext() {
        when(notificationRepository.findExpiredIds(any(), any(Limit.class)))
                .thenReturn(ids(500)).thenReturn(ids(2)).thenReturn(List.of());
        when(notificationRepository.deleteByIds(anyList())).thenReturn(500).thenReturn(2);

        notificationPurger.purgeExpired();

        // A backlog is worked through in batches rather than attempted in one statement that
        // would hold a lock for the whole of it.
        verify(notificationRepository, times(2)).deleteByIds(anyList());
    }

    @Test
    void purgeExpired_shortBatch_stopsThere() {
        when(notificationRepository.findExpiredIds(any(), any(Limit.class))).thenReturn(ids(3));
        when(notificationRepository.deleteByIds(anyList())).thenReturn(3);

        notificationPurger.purgeExpired();

        // A batch that came back short is the last one, so there is no second query to make.
        verify(notificationRepository, times(1)).findExpiredIds(any(), any(Limit.class));
    }

    @Test
    void purgeExpired_always_cutsAtTheRetentionWindow() {
        when(notificationRepository.findExpiredIds(any(), any(Limit.class))).thenReturn(List.of());
        LocalDateTime expected = LocalDateTime.now(clock).minusDays(30);

        notificationPurger.purgeExpired();

        verify(notificationRepository).findExpiredIds(
                org.mockito.ArgumentMatchers.argThat(
                        cutoff -> Math.abs(java.time.Duration.between(expected, cutoff).toSeconds()) < 5),
                any(Limit.class));
    }

    @Test
    void purgeExpired_always_readsAtMostOneBatchAtATime() {
        when(notificationRepository.findExpiredIds(any(), eq(Limit.of(500)))).thenReturn(List.of());

        notificationPurger.purgeExpired();

        // A work list of ids, not of rows: the whole backlog must never be loaded to delete it.
        verify(notificationRepository).findExpiredIds(any(), eq(Limit.of(500)));
    }

    @Test
    void purgeExpired_readAndUnreadAlike_areSubjectToTheSameWindow() {
        // The finder takes no read flag at all, which is the invariant: an unread notification
        // nobody ever opened still ages out, or the table has no upper size.
        assertThat(java.util.Arrays.stream(NotificationRepository.class.getMethods())
                .filter(method -> method.getName().equals("findExpiredIds"))
                .flatMap(method -> java.util.Arrays.stream(method.getParameterTypes()))
                .map(Class::getSimpleName))
                .containsExactly("LocalDateTime", "Limit");
    }
}
