package com.tasklean.api.domain.notification.dispatch.transport;

import com.tasklean.api.domain.notification.dispatch.NotificationDispatcher;
import com.tasklean.api.domain.notification.dispatch.NotificationPublisher;
import com.tasklean.api.domain.notification.dispatch.message.RaisedNotification;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Delivers a raised event by dispatching it in this process, for a run with no broker at all
 * ({@code notifications.transport=inprocess}). The broker is the default; this is what keeps the
 * application startable without one.
 */
@Component
@ConditionalOnProperty(name = "notifications.transport", havingValue = "inprocess")
public class InProcessNotificationPublisher implements NotificationPublisher {

    private final NotificationDispatcher notificationDispatcher;
    private final TransactionTemplate transactionTemplate;

    /**
     * @param notificationDispatcher the dispatcher this adapter runs in-process
     * @param transactionManager     the manager the dispatch's own transaction comes from
     */
    public InProcessNotificationPublisher(NotificationDispatcher notificationDispatcher,
                                          PlatformTransactionManager transactionManager) {
        this.notificationDispatcher = notificationDispatcher;
        // A template rather than @Transactional, because a self-call would bypass the proxy.
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        // REQUIRES_NEW because the common path runs in an afterCommit hook, where the producer's
        // transaction is committed but still bound: a joined one can never commit, in silence.
        this.transactionTemplate.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public void publish(RaisedNotification message) {
        transactionTemplate.executeWithoutResult(status -> notificationDispatcher.dispatch(message));
    }
}
