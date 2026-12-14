package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.common.SecretCipher;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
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

    private static final String KEY = Base64.getEncoder()
            .encodeToString("a-test-key-exactly-32-bytes-long".getBytes());

    @Mock
    private NotificationPublisher notificationPublisher;
    // Real, not mocked: what this proves is that the plaintext does not leave here.
    @Spy
    private SecretCipher notificationCipher = new SecretCipher(KEY, "TEST_ENC_KEY");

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
        // Only an ACCOUNT notice is ever waited on, so this is raised the way one really is.
        notificationHandoff.raiseAccount(NotificationEvent.VERIFICATION_CODE_SENT, "usr-1",
                NotificationContext.builder().build(), "123456");

        // Inline, inside the caller's transaction: somebody is waiting for this email, so a
        // failed hand-off has to roll the request back rather than be logged and forgotten.
        verify(notificationPublisher).publish(any(AccountNotificationMessage.class));
    }

    @Test
    void raise_waitedOnEventFailsToHandOff_failsTheRequest() {
        doThrow(new IllegalStateException("broker down"))
                .when(notificationPublisher).publish(any());
        TransactionSynchronizationManager.initSynchronization();

        assertThatThrownBy(() -> notificationHandoff.raiseAccount(
                NotificationEvent.REGISTRATION_ON_EXISTING_EMAIL, "usr-1",
                NotificationContext.builder().build(), null))
                .isInstanceOf(IllegalStateException.class);
    }

    // --- account notices: the credential is ciphertext before it goes anywhere ---

    @Test
    void raiseAccount_withASecret_publishesItEncrypted() {
        notificationHandoff.raiseAccount(NotificationEvent.PASSWORD_RESET_LINK, "usr-1",
                NotificationContext.builder().build(), "the-raw-reset-token");

        // The broker, its management UI and its dead-letter queues must hold ciphertext only: the
        // stored copy of a reset token is hashed, so this message is its only plaintext home.
        verify(notificationPublisher).publish(argThat(message -> {
            String secret = ((AccountNotificationMessage) message).secret();
            assertThat(secret).isNotNull().doesNotContain("the-raw-reset-token");
            assertThat(notificationCipher.decrypt(secret)).isEqualTo("the-raw-reset-token");
            return true;
        }));
    }

    @Test
    void raiseAccount_withNoSecret_publishesNone() {
        notificationHandoff.raiseAccount(NotificationEvent.PASSWORD_CHANGED, "usr-1",
                NotificationContext.builder().build(), null);

        verify(notificationPublisher).publish(argThat(message ->
                ((AccountNotificationMessage) message).secret() == null));
    }
}
