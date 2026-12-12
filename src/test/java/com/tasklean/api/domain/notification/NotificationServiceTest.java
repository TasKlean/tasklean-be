package com.tasklean.api.domain.notification;

import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.notification.dto.NotificationResponse;
import com.tasklean.api.domain.user.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the one rule this service enforces: a notification is reachable only by the person it
 * belongs to, and that scoping lives in the query rather than in a check after the fact.
 */
@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    private static final Long CALLER = 1L;
    private static final String NOTIFICATION_UID = "ntf-1";

    @Mock
    private NotificationRepository notificationRepository;

    @Spy
    private Clock clock = Clock.systemUTC();

    @InjectMocks
    private NotificationService notificationService;

    private static Notification ownedBy(Long userId) {
        return Notification.builder()
                .idNotification(5L)
                .uid(NOTIFICATION_UID)
                .type("TASK_ASSIGNED")
                .title("New task assigned")
                .message("Clean kitchen counters")
                .isRead(false)
                .user(User.builder().idUser(userId).build())
                .build();
    }

    @Test
    void markAsRead_callersOwnNotification_marksItReadAndStampsTheTime() {
        Notification own = ownedBy(CALLER);
        when(notificationRepository.findByUidAndUserIdUser(NOTIFICATION_UID, CALLER))
                .thenReturn(Optional.of(own));
        when(notificationRepository.save(own)).thenReturn(own);

        NotificationResponse response = notificationService.markAsRead(CALLER, NOTIFICATION_UID);

        assertThat(response.getIsRead()).isTrue();
        assertThat(own.getReadAt()).isNotNull();
    }

    @Test
    void markAsRead_notTheCallersNotification_throwsNotFound() {
        // The scoped finder returns nothing for somebody else's row, so the service cannot tell
        // "not yours" from "does not exist" — which is the point.
        when(notificationRepository.findByUidAndUserIdUser(NOTIFICATION_UID, CALLER))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> notificationService.markAsRead(CALLER, NOTIFICATION_UID))
                .isInstanceOf(ResourceNotFoundException.class);

        verify(notificationRepository, never()).save(any());
    }

    @Test
    void markAsRead_alreadyRead_isIdempotentOnTheReadFlag() {
        Notification own = ownedBy(CALLER);
        own.setIsRead(true);
        when(notificationRepository.findByUidAndUserIdUser(NOTIFICATION_UID, CALLER))
                .thenReturn(Optional.of(own));
        when(notificationRepository.save(own)).thenReturn(own);

        assertThat(notificationService.markAsRead(CALLER, NOTIFICATION_UID).getIsRead()).isTrue();
    }

    @Test
    void getMyNotifications_queriesOnlyTheCaller() {
        when(notificationRepository.findByUserIdUserOrderByDateCreatedDesc(CALLER))
                .thenReturn(List.of(ownedBy(CALLER)));

        assertThat(notificationService.getMyNotifications(CALLER)).hasSize(1);

        verify(notificationRepository).findByUserIdUserOrderByDateCreatedDesc(CALLER);
    }

    @Test
    void getMyUnreadNotifications_queriesOnlyTheCaller() {
        when(notificationRepository.findByUserIdUserAndIsReadFalseOrderByDateCreatedDesc(CALLER))
                .thenReturn(List.of(ownedBy(CALLER)));

        assertThat(notificationService.getMyUnreadNotifications(CALLER)).hasSize(1);

        verify(notificationRepository).findByUserIdUserAndIsReadFalseOrderByDateCreatedDesc(CALLER);
    }

    @Test
    void getMyUnreadCount_queriesOnlyTheCaller() {
        when(notificationRepository.countByUserIdUserAndIsReadFalse(CALLER)).thenReturn(3L);

        assertThat(notificationService.getMyUnreadCount(CALLER)).isEqualTo(3L);
    }
}
