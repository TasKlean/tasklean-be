package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * When a raised event is handed off, and what a failed hand-off costs. The whole point of the two
 * paths: an event somebody is waiting on fails the request, and everything else cannot.
 */
@ExtendWith(MockitoExtension.class)
class NotificationHandoffTest {

    @Mock
    private NotificationPublisher notificationPublisher;

    @InjectMocks
    private NotificationHandoff notificationHandoff;

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static NotificationContext context() {
        return NotificationContext.builder().groupUid("grp-1").build();
    }

    @Test
    void raise_insideATransaction_waitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        notificationHandoff.raise(NotificationEvent.TASK_ASSIGNED, context());

        // Publishing before the commit would announce a change that can still roll back.
        verify(notificationPublisher, never()).publish(any());
    }

    @Test
    void raise_afterTheCommit_publishes() {
        TransactionSynchronizationManager.initSynchronization();
        notificationHandoff.raise(NotificationEvent.TASK_ASSIGNED, context());

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(synchronization -> synchronization.afterCommit());

        verify(notificationPublisher).publish(any(NotificationMessage.class));
    }

    @Test
    void raise_noTransactionOpen_publishesStraightAway() {
        notificationHandoff.raise(NotificationEvent.TASK_ASSIGNED, context());

        verify(notificationPublisher).publish(any(NotificationMessage.class));
    }

    @Test
    void raise_handOffFailsAfterTheCommit_doesNotUndoTheCallersWork() {
        doThrow(new IllegalStateException("broker down"))
                .when(notificationPublisher).publish(any());
        TransactionSynchronizationManager.initSynchronization();
        notificationHandoff.raise(NotificationEvent.TASK_ASSIGNED, context());

        // The caller's change has already committed, so there is nothing left to roll back: the
        // failure is logged and that one notification is lost.
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(synchronization -> synchronization.afterCommit());
    }

    @Test
    void raise_eventSomebodyIsWaitingOn_publishesInlineSoAFailureReachesTheCaller() {
        notificationHandoff.raise(NotificationEvent.VERIFICATION_CODE_SENT, context());

        // Inline, inside the caller's transaction: somebody is waiting for this email, so a
        // failed hand-off has to roll the request back rather than be logged and forgotten.
        verify(notificationPublisher).publish(any(NotificationMessage.class));
    }

    @Test
    void raise_waitedOnEventFailsToHandOff_failsTheRequest() {
        doThrow(new IllegalStateException("broker down"))
                .when(notificationPublisher).publish(any());
        TransactionSynchronizationManager.initSynchronization();

        assertThatThrownBy(() ->
                notificationHandoff.raise(NotificationEvent.VERIFICATION_CODE_RESENT, context()))
                .isInstanceOf(IllegalStateException.class);
    }
}
