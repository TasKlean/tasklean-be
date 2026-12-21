package com.tasklean.api.domain.notification.dispatch.transport;

import com.tasklean.api.domain.notification.dispatch.NotificationDispatcher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The adapter's one real decision: the dispatch gets a transaction of its own.
 */
@ExtendWith(MockitoExtension.class)
class InProcessNotificationPublisherTest {

    @Mock
    private NotificationDispatcher notificationDispatcher;
    @Mock
    private PlatformTransactionManager transactionManager;

    @Test
    void publish_always_runsInItsOwnTransaction() {
        InProcessNotificationPublisher publisher =
                new InProcessNotificationPublisher(notificationDispatcher, transactionManager);

        TransactionTemplate template = (TransactionTemplate)
                ReflectionTestUtils.getField(publisher, "transactionTemplate");

        // Joining would be silent data loss: in an afterCommit hook the producer's transaction is
        // committed but still bound, so a joined one never commits and the writes are discarded.
        assertThat(template.getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
}
