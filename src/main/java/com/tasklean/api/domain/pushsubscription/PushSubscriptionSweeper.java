package com.tasklean.api.domain.pushsubscription;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.List;

/**
 * Removes push addresses belonging to devices nobody signs in on any more, so the table has an
 * upper size that does not depend on how many browsers an account has passed through.
 *
 * <p>This is housekeeping, not delivery: a notification is never sent to one of these rows anyway,
 * the fan-out already requiring a live session. It exists because nothing else would ever reclaim
 * them - an address the browser itself threw away is replaced on the next visit, but a device that
 * never comes back leaves its row behind for good.
 */
@Slf4j
@Component
public class PushSubscriptionSweeper {

    private final PushSubscriptionRepository pushSubscriptionRepository;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    /** How long an address outlives the last session on its device. */
    @Value("${push.subscription-retention:P30D}")
    private Period retention;

    /** How many rows one transaction removes, so a sweep never holds a long-running lock. */
    @Value("${push.sweep-batch:200}")
    private int batch;

    /**
     * @param pushSubscriptionRepository the addresses to sweep
     * @param clock                      the UTC clock the cutoff is measured against
     * @param transactionManager         the manager each batch's transaction comes from
     */
    public PushSubscriptionSweeper(PushSubscriptionRepository pushSubscriptionRepository,
                                   Clock clock, PlatformTransactionManager transactionManager) {
        this.pushSubscriptionRepository = pushSubscriptionRepository;
        this.clock = clock;
        // A template rather than @Transactional: a self-call would bypass the proxy and run every
        // batch in no transaction at all.
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** Scheduled sweep - drops addresses whose device has had no session in the window, daily. */
    @Scheduled(fixedRate = 24 * 60 * 60 * 1000)
    public void sweepAbandoned() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime before = now.minus(retention);
        int removed = 0;

        while (true) {
            int inBatch = sweepBatch(before, now);
            removed += inBatch;
            if (inBatch < batch) {
                break;
            }
        }

        if (removed > 0) {
            log.info("Push subscriptions swept: count={} noSessionSince={}", removed, before);
        }
    }

    private int sweepBatch(LocalDateTime before, LocalDateTime now) {
        return transactionTemplate.execute(status -> {
            List<Long> abandoned =
                    pushSubscriptionRepository.findAbandonedIds(before, now, Limit.of(batch));
            return abandoned.isEmpty() ? 0 : pushSubscriptionRepository.deleteByIds(abandoned);
        });
    }
}
