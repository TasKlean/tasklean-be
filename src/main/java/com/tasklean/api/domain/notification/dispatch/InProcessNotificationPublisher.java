package com.tasklean.api.domain.notification.dispatch;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Delivers a raised event by dispatching it in this process, which is what the pipeline does until
 * a broker sits in the middle. Swapping in the queue means replacing this adapter and nothing else.
 */
@Component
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
    public void publish(NotificationMessage message) {
        transactionTemplate.executeWithoutResult(status -> notificationDispatcher.dispatch(message));
    }
}
