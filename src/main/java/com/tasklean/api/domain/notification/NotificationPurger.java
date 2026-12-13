package com.tasklean.api.domain.notification;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Removes notifications past the retention window. One flat rule, read or unread, so the table has
 * an upper size that does not depend on how anybody uses the app.
 *
 * <p>Its own component because the deletion is unlike anything else here: it is the only hard
 * delete outside {@code task_tag}, and it runs in batches so one sweep never holds a long
 * transaction over a table clients are reading.
 */
@Slf4j
@Component
public class NotificationPurger {

    private final NotificationRepository notificationRepository;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    /** How long a notification is kept. Flat, read or unread. */
    @Value("${notifications.retention:P30D}")
    private java.time.Period retention;

    /** How many rows one transaction removes, so a purge never holds a long-running lock. */
    @Value("${notifications.purge-batch:500}")
    private int batch;

    /**
     * @param notificationRepository the notifications to purge from
     * @param clock                  the UTC clock the cutoff is measured against
     * @param transactionManager     the manager each batch's transaction comes from
     */
    public NotificationPurger(NotificationRepository notificationRepository, Clock clock,
                              PlatformTransactionManager transactionManager) {
        this.notificationRepository = notificationRepository;
        this.clock = clock;
        // A template rather than @Transactional: a self-call would bypass the proxy and run every
        // batch in no transaction at all.
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** Scheduled purge - removes what has aged out of the retention window, daily. */
    @Scheduled(fixedRate = 24 * 60 * 60 * 1000)
    public void purgeExpired() {
        LocalDateTime before = LocalDateTime.now(clock).minus(retention);
        int removed = 0;

        // A batch at a time, each in its own transaction, so a backlog is worked through rather
        // than attempted in one statement that would hold a lock for the whole of it.
        while (true) {
            int inBatch = purgeBatch(before);
            removed += inBatch;
            if (inBatch < batch) {
                break;
            }
        }

        if (removed > 0) {
            log.info("Notifications purged: count={} olderThan={}", removed, before);
        }
    }

    private int purgeBatch(LocalDateTime before) {
        return transactionTemplate.execute(status -> {
            List<Long> expired = notificationRepository.findExpiredIds(before, Limit.of(batch));
            return expired.isEmpty() ? 0 : notificationRepository.deleteByIds(expired);
        });
    }
}
