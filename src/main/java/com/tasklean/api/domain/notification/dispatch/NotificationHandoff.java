package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.common.SecretCipher;
import com.tasklean.api.config.EncryptionConfig;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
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

    // Encrypted here rather than at the eight call sites: a credential must be ciphertext before
    // it reaches the broker, and one place to do it is one place to get it wrong.
    @Qualifier(EncryptionConfig.NOTIFICATION_CIPHER)
    private final SecretCipher notificationCipher;

    /**
     * Raises a group event for delivery.
     *
     * @param event   the event that happened
     * @param context the occurrence, snapshotted by the caller
     */
    public void raise(NotificationEvent event, NotificationContext context) {
        handOff(NotificationMessage.of(event, context));
    }

    /**
     * Raises an account notice for delivery.
     *
     * @param event   the account event that happened
     * @param userUid the account it is about, which is also its only recipient
     * @param context what the notice may keep — a device name and address, or an empty context
     * @param secret  the verification code or reset token in the clear, encrypted here before it
     *                goes anywhere; null for a notice that interpolates nothing
     */
    public void raiseAccount(NotificationEvent event, String userUid, NotificationContext context,
                             String secret) {
        String protectedSecret = secret == null ? null : notificationCipher.encrypt(secret);
        handOff(AccountNotificationMessage.of(event, userUid, context, protectedSecret));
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
