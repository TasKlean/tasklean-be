package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.message.AccountNotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.RaisedNotification;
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
     * Raises a group event for delivery.
     *
     * @param event   the event that happened
     * @param context the occurrence, snapshotted by the caller
     */
    public void raiseGroupNotification(NotificationEvent event, NotificationContext context) {
        handOff(NotificationMessage.of(event, context));
    }

    /**
     * Raises an account notice that interpolates nothing and keeps no context, which is thirteen of
     * the sixteen.
     *
     * @param event   the account event that happened
     * @param userUid the account it is about, which is also its only recipient
     */
    public void raiseAccountNotification(NotificationEvent event, String userUid) {
        raiseAccountNotification(event, userUid, NotificationContext.builder().build(), null);
    }

    /**
     * Raises an account notice for delivery.
     *
     * @param event   the account event that happened
     * @param userUid the account it is about, which is also its only recipient
     * @param context what the notice may keep — a device name and address, or an empty context
     * @param secret  the verification code or reset token in the clear; null for a notice that
     *                interpolates nothing. Nothing is encrypted here — the wire seals the whole
     *                payload, so nothing above the publisher port knows about a cipher at all
     */
    public void raiseAccountNotification(NotificationEvent event, String userUid,
                                         NotificationContext context, String secret) {
        handOff(AccountNotificationMessage.of(event, userUid, context, secret));
    }

    private void handOff(RaisedNotification message) {
        NotificationEvent event = message.event();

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
    private void publishQuietly(RaisedNotification message) {
        try {
            notificationPublisher.publish(message);
        } catch (Exception e) {
            log.error("Notification hand-off failed: id={} event={}", message.id(),
                    message.event().name(), e);
        }
    }
}
