package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class NotificationEventListenerTest {

    @Mock
    private NotificationDispatcher notificationDispatcher;

    @InjectMocks
    private NotificationEventListener notificationEventListener;

    @Test
    void onNotification_messageReceived_handsItToTheDispatcher() {
        NotificationMessage message = message();

        notificationEventListener.onNotification(message);

        verify(notificationDispatcher).dispatch(message);
    }

    @Test
    void onNotification_dispatchFails_letsTheExceptionOut() {
        doThrow(new IllegalStateException("database down"))
                .when(notificationDispatcher).dispatch(any());

        // Swallowing it here would acknowledge the message, so a transient failure would lose the
        // notification instead of being retried and then parked.
        assertThatThrownBy(() -> notificationEventListener.onNotification(message()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void onAccountNotification_noticeReceived_handsItToTheDispatcher() {
        AccountNotificationMessage notice = AccountNotificationMessage.of(
                NotificationEvent.PASSWORD_CHANGED, "usr-1",
                NotificationContext.builder().build(), null);

        // Its own handler, because the container picks one per payload shape: a shape it does not
        // recognise has to fail rather than be acknowledged by a handler that takes anything.
        notificationEventListener.onAccountNotification(notice);

        verify(notificationDispatcher).dispatch(notice);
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
