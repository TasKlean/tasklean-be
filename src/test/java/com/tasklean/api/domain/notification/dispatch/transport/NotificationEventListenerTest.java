package com.tasklean.api.domain.notification.dispatch.transport;

import com.tasklean.api.common.SecretCipher;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.NotificationDispatcher;
import com.tasklean.api.domain.notification.dispatch.SealedMessage;
import com.tasklean.api.domain.notification.dispatch.message.AccountNotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.wire.NotificationWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class NotificationEventListenerTest {

    @Mock
    private NotificationDispatcher notificationDispatcher;

    // Real, so what the dispatcher receives is what a producer actually sealed rather than whatever
    // a mock was told to return.
    private final NotificationWire notificationWire = new NotificationWire(new SecretCipher(
            Base64.getEncoder().encodeToString("a-test-key-exactly-32-bytes-long".getBytes()),
            "TEST_KEY"));

    private NotificationEventListener listener() {
        return new NotificationEventListener(notificationDispatcher, notificationWire);
    }

    @Test
    void onNotification_aSealedGroupEvent_handsTheOpenedEventToTheDispatcher() {
        NotificationMessage message = message();

        listener().onNotification(notificationWire.seal(message));

        verify(notificationDispatcher).dispatch(message);
    }

    @Test
    void onNotification_aSealedAccountNotice_handsTheOpenedNoticeToTheDispatcher() {
        AccountNotificationMessage notice = AccountNotificationMessage.of(
                NotificationEvent.PASSWORD_CHANGED, "usr-1",
                NotificationContext.builder().build(), null);

        // One handler for both: the shape comes from the event's class, not from a type named on
        // the wire, because every queue now carries the same envelope.
        listener().onNotification(notificationWire.seal(notice));

        verify(notificationDispatcher).dispatch(notice);
    }

    @Test
    void onNotification_dispatchFails_letsTheExceptionOut() {
        doThrow(new IllegalStateException("database down"))
                .when(notificationDispatcher).dispatch(any());

        // Swallowing it here would acknowledge the message, so a transient failure would lose the
        // notification instead of being retried and then parked.
        assertThatThrownBy(() -> listener().onNotification(notificationWire.seal(message())))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void onNotification_aPayloadThatWillNotOpen_letsTheExceptionOut() {
        // Same treatment as a failed dispatch, which is the point: a message sealed under a key
        // this process does not have must park, never be acknowledged as delivered.
        assertThatThrownBy(() -> listener().onNotification(new SealedMessage(
                "ntf-1", NotificationEvent.TASK_ASSIGNED, "not-ciphertext")))
                .isInstanceOf(IllegalStateException.class);
    }

    private NotificationMessage message() {
        return NotificationMessage.of(NotificationEvent.TASK_ASSIGNED,
                NotificationContext.builder()
                        .groupUid("grp-1").groupName("Flat")
                        .actorMemberUid("gm-1").actorName("Alice")
                        .taskUid("tsk-1").taskName("Bins")
                        .targetMemberUid("gm-2").targetName("Bob")
                        .build());
    }
}
