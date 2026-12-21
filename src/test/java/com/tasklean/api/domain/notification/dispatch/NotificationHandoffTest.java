package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.message.AccountNotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.wire.NotificationWire;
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
import static org.mockito.ArgumentMatchers.argThat;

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
    void raiseGroupNotification_insideATransaction_waitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_ASSIGNED, context());

        // Publishing before the commit would announce a change that can still roll back.
        verify(notificationPublisher, never()).publish(any());
    }

    @Test
    void raiseGroupNotification_afterTheCommit_publishes() {
        TransactionSynchronizationManager.initSynchronization();
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_ASSIGNED, context());

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(synchronization -> synchronization.afterCommit());

        verify(notificationPublisher).publish(any(NotificationMessage.class));
    }

    @Test
    void raiseGroupNotification_noTransactionOpen_publishesStraightAway() {
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_ASSIGNED, context());

        verify(notificationPublisher).publish(any(NotificationMessage.class));
    }

    @Test
    void raiseGroupNotification_handOffFailsAfterTheCommit_doesNotUndoTheCallersWork() {
        doThrow(new IllegalStateException("broker down"))
                .when(notificationPublisher).publish(any());
        TransactionSynchronizationManager.initSynchronization();
        notificationHandoff.raiseGroupNotification(NotificationEvent.TASK_ASSIGNED, context());

        // The caller's change has already committed, so there is nothing left to roll back: the
        // failure is logged and that one notification is lost.
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(synchronization -> synchronization.afterCommit());
    }

    @Test
    void raiseGroupNotification_eventSomebodyIsWaitingOn_publishesInlineSoAFailureReachesTheCaller() {
        // Only an ACCOUNT notice is ever waited on, so this is raised the way one really is.
        notificationHandoff.raiseAccountNotification(NotificationEvent.VERIFICATION_CODE_SENT, "usr-1",
                NotificationContext.builder().build(), "123456");

        // Inline, inside the caller's transaction: somebody is waiting for this email, so a
        // failed hand-off has to roll the request back rather than be logged and forgotten.
        verify(notificationPublisher).publish(any(AccountNotificationMessage.class));
    }

    @Test
    void raiseGroupNotification_waitedOnEventFailsToHandOff_failsTheRequest() {
        doThrow(new IllegalStateException("broker down"))
                .when(notificationPublisher).publish(any());
        TransactionSynchronizationManager.initSynchronization();

        assertThatThrownBy(() -> notificationHandoff.raiseAccountNotification(
                NotificationEvent.REGISTRATION_ON_EXISTING_EMAIL, "usr-1",
                NotificationContext.builder().build(), null))
                .isInstanceOf(IllegalStateException.class);
    }

    // --- account notices: the credential passes through untouched ---

    @Test
    void raiseAccountNotification_withASecret_passesItThroughInTheClear() {
        notificationHandoff.raiseAccountNotification(NotificationEvent.PASSWORD_RESET_LINK, "usr-1",
                NotificationContext.builder().build(), "the-raw-reset-token");

        // Nothing is encrypted above the publisher port. That the broker never sees this in the
        // clear is NotificationWire's property, and NotificationWireTest is where it is proved.
        verify(notificationPublisher).publish(argThat(message ->
                "the-raw-reset-token".equals(((AccountNotificationMessage) message).secret())));
    }

    @Test
    void raiseAccountNotification_withNoSecret_publishesNone() {
        notificationHandoff.raiseAccountNotification(NotificationEvent.PASSWORD_CHANGED, "usr-1",
                NotificationContext.builder().build(), null);

        verify(notificationPublisher).publish(argThat(message ->
                ((AccountNotificationMessage) message).secret() == null));
    }
}
