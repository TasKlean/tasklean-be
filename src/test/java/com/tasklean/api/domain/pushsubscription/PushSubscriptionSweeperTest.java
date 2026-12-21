package com.tasklean.api.domain.pushsubscription;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Limit;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.List;
import java.util.stream.LongStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The sweep works through a backlog a batch at a time, and stops when a batch comes back short.
 */
@ExtendWith(MockitoExtension.class)
class PushSubscriptionSweeperTest {

    private static final int BATCH = 2;

    @Mock
    private PushSubscriptionRepository pushSubscriptionRepository;
    @Mock
    private PlatformTransactionManager transactionManager;

    private final Clock clock = Clock.systemUTC();

    private PushSubscriptionSweeper sweeper;

    @BeforeEach
    void setUp() {
        sweeper = new PushSubscriptionSweeper(pushSubscriptionRepository, clock, transactionManager);
        ReflectionTestUtils.setField(sweeper, "retention", Period.ofDays(30));
        ReflectionTestUtils.setField(sweeper, "batch", BATCH);
        TransactionStatus status = new DefaultTransactionStatus(
                null, null, true, true, false, false, false, null);
        when(transactionManager.getTransaction(any())).thenReturn(status);
    }

    private static List<Long> ids(int count) {
        return LongStream.rangeClosed(1, count).boxed().toList();
    }

    @Test
    void sweepAbandoned_nothingAbandoned_deletesNothing() {
        when(pushSubscriptionRepository.findAbandonedIds(any(), any(), eq(Limit.of(BATCH))))
                .thenReturn(List.of());

        sweeper.sweepAbandoned();

        verify(pushSubscriptionRepository, never()).deleteByIds(anyList());
    }

    @Test
    void sweepAbandoned_moreThanOneBatch_worksThroughUntilOneComesBackShort() {
        when(pushSubscriptionRepository.findAbandonedIds(any(), any(), eq(Limit.of(BATCH))))
                .thenReturn(ids(BATCH), ids(BATCH), ids(1));
        when(pushSubscriptionRepository.deleteByIds(anyList())).thenReturn(BATCH, BATCH, 1);

        sweeper.sweepAbandoned();

        // A full batch means there may be more; a short one is the end of the backlog.
        verify(pushSubscriptionRepository, times(3)).deleteByIds(anyList());
    }

    @Test
    void sweepAbandoned_always_measuresTheCutoffFromTheRetentionWindow() {
        LocalDateTime before = LocalDateTime.now(clock).minusDays(30);
        when(pushSubscriptionRepository.findAbandonedIds(any(), any(), eq(Limit.of(BATCH))))
                .thenReturn(List.of());

        sweeper.sweepAbandoned();

        verify(pushSubscriptionRepository).findAbandonedIds(
                org.mockito.ArgumentMatchers.argThat(
                        cutoff -> !cutoff.isBefore(before.minusMinutes(1))
                                && !cutoff.isAfter(before.plusMinutes(1))),
                any(), eq(Limit.of(BATCH)));
    }
}
