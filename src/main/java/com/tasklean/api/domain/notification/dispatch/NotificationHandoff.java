package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The one entry point a domain service uses to raise a notification, and the one place that decides
 * when the hand-off happens.
 *
 * <p>An event somebody is waiting on hands off <em>inside</em> the caller's transaction, so a
 * failure takes the domain change down with it and the caller is told to retry - a verification
 * email that never arrives is worse than a registration that has to be repeated. Everything else
 * hands off after the commit, where a failure costs that one notification and never the action
 * somebody just took.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationHandoff {

    private final NotificationPublisher notificationPublisher;

    /**
     * Raises an event for delivery.
     *
     * @param event   the event that happened
     * @param context the occurrence, snapshotted by the caller
     */
    public void raise(NotificationEvent event, NotificationContext context) {
        NotificationMessage message = NotificationMessage.of(event, context);

        if (event.isFailsRequest()) {
            notificationPublisher.publish(message);
            return;
        }

        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            publishQuietly(message);
            return;
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                publishQuietly(message);
            }
        });
    }

    // Nothing is listening behind this, the caller's work having already committed, so the
    // exception is logged here or it is lost.
    private void publishQuietly(NotificationMessage message) {
        try {
            notificationPublisher.publish(message);
        } catch (Exception e) {
            log.error("Notification hand-off failed: id={} event={}", message.id(),
                    message.event().name(), e);
        }
    }
}
