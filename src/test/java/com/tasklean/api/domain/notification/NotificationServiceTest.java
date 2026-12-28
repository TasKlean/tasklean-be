package com.tasklean.api.domain.notification;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dto.NotificationSummaryResponse;
import com.tasklean.api.domain.user.User;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.tasklean.api.common.KeysetCursor;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.notification.dto.NotificationPage;
import com.tasklean.api.domain.notification.dto.NotificationQueryRequest;
import com.tasklean.api.domain.notification.dto.NotificationResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Limit;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The caller's own notifications. Every case here is about one of two things: that a query is
 * scoped to the caller, and that a page hands out a cursor only when there is really more.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationServiceTest {

    private static final Long USER_ID = 7L;
    private static final LocalDateTime NOW = LocalDateTime.now(ZoneOffset.UTC);

    @Mock
    private NotificationRepository notificationRepository;

    @Mock
    private KeysetCursor keysetCursor;

    @Spy
    private Clock clock = Clock.systemUTC();

    private NotificationService notificationService;

    @BeforeEach
    void setUp() {
        notificationService = new NotificationService(notificationRepository,
                new NotificationSettingsLink("https://app.tasklean.test/"), keysetCursor, clock);
    }

    private static Notification entry(String uid, String groupUid) {
        return Notification.builder()
                .uid(uid)
                .event(NotificationEvent.TASK_ASSIGNED.name())
                .context(NotificationContext.builder().groupUid(groupUid).build())
                .isRead(false)
                .dateCreated(NOW)
                .user(User.builder().idUser(USER_ID).build())
                .build();
    }

    private static NotificationQueryRequest query(String cursor, Integer limit) {
        NotificationQueryRequest q = new NotificationQueryRequest();
        q.setCursor(cursor);
        q.setLimit(limit);
        return q;
    }

    @Test
    void getMySummary_always_readsTwoAggregatesAndNoNotifications() {
        when(notificationRepository.countByUserIdUserAndIsReadFalse(USER_ID)).thenReturn(3L);
        when(notificationRepository.findNewestMoment(USER_ID)).thenReturn(Optional.of(NOW));

        NotificationSummaryResponse summary = notificationService.getMySummary(USER_ID);

        assertThat(summary.unread()).isEqualTo(3);
        assertThat(summary.newestAt()).isEqualTo(NOW);
        // The call a client polls, so reading a single notification would be the bug.
        verify(notificationRepository, never()).findPage(anyLong(), any(Limit.class));
    }

    @Test
    void getMySummary_noNotifications_reportsNoNewestMoment() {
        when(notificationRepository.countByUserIdUserAndIsReadFalse(USER_ID)).thenReturn(0L);
        when(notificationRepository.findNewestMoment(USER_ID)).thenReturn(Optional.empty());

        assertThat(notificationService.getMySummary(USER_ID).newestAt()).isNull();
    }

    @Test
    void getMySummary_always_carriesTheSettingsLink() {
        when(notificationRepository.findNewestMoment(USER_ID)).thenReturn(Optional.empty());

        // The way out of a notification is a link on the notification, not a screen to go find.
        assertThat(notificationService.getMySummary(USER_ID).settingsUrl())
                .isEqualTo("https://app.tasklean.test/app/settings/notifications");
    }

    @Test
    void getMyNotifications_moreThanThePageHolds_handsOutACursor() {
        when(notificationRepository.findPage(eq(USER_ID), any(Limit.class)))
                .thenReturn(List.of(entry("ntf-1", "grp-1"), entry("ntf-2", "grp-1")));
        when(keysetCursor.encode(any(), anyString())).thenReturn("next");

        NotificationPage page = notificationService.getMyNotifications(USER_ID, query(null, 1));

        // One row more than the page holds is read, so a cursor means a further one really exists.
        assertThat(page.getItems()).hasSize(1);
        assertThat(page.getNextCursor()).isEqualTo("next");
    }

    @Test
    void getMyNotifications_noLimitGiven_fallsBackToThePageSize() {
        when(notificationRepository.findPage(eq(USER_ID), any(Limit.class)))
                .thenReturn(List.of(entry("ntf-1", "grp-1")));

        // A parameter sent with no value binds null rather than the field's default. Read as zero
        // it made every page look full, and the row was dropped to make room for a cursor.
        NotificationPage page = notificationService.getMyNotifications(USER_ID, query(null, null));

        assertThat(page.getItems()).hasSize(1);
        assertThat(page.getNextCursor()).isNull();
    }

    @Test
    void getMyNotifications_exactlyThePageHolds_handsOutNoCursor() {
        when(notificationRepository.findPage(eq(USER_ID), any(Limit.class)))
                .thenReturn(List.of(entry("ntf-1", "grp-1")));

        NotificationPage page = notificationService.getMyNotifications(USER_ID, query(null, 1));

        assertThat(page.getItems()).hasSize(1);
        assertThat(page.getNextCursor()).isNull();
    }

    @Test
    void getMyNotifications_cursorGiven_resumesAfterThatPosition() {
        when(keysetCursor.decode("page-2")).thenReturn(new KeysetCursor.Position(NOW, "ntf-9"));
        when(notificationRepository.findPageAfter(eq(USER_ID), eq(NOW), eq("ntf-9"), any(Limit.class)))
                .thenReturn(List.of());

        notificationService.getMyNotifications(USER_ID, query("page-2", 20));

        // A finder per shape rather than a null guard: Postgres cannot type a bare parameter
        // inside an "is null" test.
        verify(notificationRepository).findPageAfter(eq(USER_ID), eq(NOW), eq("ntf-9"), any(Limit.class));
        verify(notificationRepository, never()).findPage(anyLong(), any(Limit.class));
    }

    @Test
    void getMyNotifications_unreadOnly_readsTheUnreadFinder() {
        NotificationQueryRequest q = query(null, 20);
        q.setUnreadOnly(true);
        when(notificationRepository.findUnreadPage(eq(USER_ID), any(Limit.class)))
                .thenReturn(List.of());

        notificationService.getMyNotifications(USER_ID, q);

        verify(notificationRepository).findUnreadPage(eq(USER_ID), any(Limit.class));
        verify(notificationRepository, never()).findPage(anyLong(), any(Limit.class));
    }

    @Test
    void getMyNotifications_unreadOnlyWithACursor_staysOnTheUnreadFinder() {
        NotificationQueryRequest q = query("page-2", 20);
        q.setUnreadOnly(true);
        when(keysetCursor.decode("page-2")).thenReturn(new KeysetCursor.Position(NOW, "ntf-9"));
        when(notificationRepository.findUnreadPageAfter(eq(USER_ID), eq(NOW), eq("ntf-9"), any(Limit.class)))
                .thenReturn(List.of());

        notificationService.getMyNotifications(USER_ID, q);

        // A cursor belongs to one filter: resuming an unread page on the unfiltered finder would
        // return rows the first page had already excluded.
        verify(notificationRepository).findUnreadPageAfter(eq(USER_ID), eq(NOW), eq("ntf-9"), any(Limit.class));
        verify(notificationRepository, never()).findPageAfter(anyLong(), any(), anyString(), any(Limit.class));
    }

    @Test
    void getMyNotifications_always_reportsTheUnreadCountForTheBadge() {
        when(notificationRepository.findPage(eq(USER_ID), any(Limit.class))).thenReturn(List.of());
        when(notificationRepository.countByUserIdUserAndIsReadFalse(USER_ID)).thenReturn(12L);

        // The badge must not shrink as the reader pages, so the count is of the feed rather than
        // of what is left after the cursor.
        assertThat(notificationService.getMyNotifications(USER_ID, query("page-2", 20)).getUnread())
                .isEqualTo(12L);
    }

    @Test
    void getMyNotifications_always_linksToTheGroupTheNotificationIsAbout() {
        when(notificationRepository.findPage(eq(USER_ID), any(Limit.class)))
                .thenReturn(List.of(entry("ntf-1", "grp-7")));

        NotificationResponse item =
                notificationService.getMyNotifications(USER_ID, query(null, 20)).getItems().getFirst();

        assertThat(item.settingsUrl())
                .isEqualTo("https://app.tasklean.test/app/groups/grp-7/settings/notifications");
    }

    @Test
    void getMyNotifications_always_publishesNoRenderedText() {
        when(notificationRepository.findPage(eq(USER_ID), any(Limit.class)))
                .thenReturn(List.of(entry("ntf-1", "grp-1")));

        NotificationResponse item =
                notificationService.getMyNotifications(USER_ID, query(null, 20)).getItems().getFirst();

        // The client renders the sentence, which is what makes it translatable: the response
        // carries the event and the occurrence, never a title or a message.
        assertThat(item.event()).isEqualTo("TASK_ASSIGNED");
        assertThat(item.context()).isNotNull();
    }

    @Test
    void getMyNotifications_always_saysWhetherTheCallerIsWhoTheEventIsAbout() {
        Notification mine = entry("ntf-1", "grp-1");
        mine.setAboutRecipient(true);
        when(notificationRepository.findPage(eq(USER_ID), any(Limit.class)))
                .thenReturn(List.of(mine));

        // Published rather than left to the client, which would otherwise need its own membership
        // uid for every group behind the panel - and would have none for a group it was removed
        // from, which is the case the field exists for.
        assertThat(notificationService.getMyNotifications(USER_ID, query(null, 20))
                .getItems().getFirst().aboutMe()).isTrue();
    }

    @Test
    void markAsRead_theCallersOwn_stampsTheReadTime() {
        Notification entry = entry("ntf-1", "grp-1");
        when(notificationRepository.findByUidAndUserIdUser("ntf-1", USER_ID))
                .thenReturn(Optional.of(entry));
        when(notificationRepository.save(entry)).thenReturn(entry);

        NotificationResponse response = notificationService.markAsRead(USER_ID, "ntf-1");

        assertThat(response.isRead()).isTrue();
        assertThat(response.readAt()).isNotNull();
    }

    @Test
    void markAsRead_somebodyElsesNotification_isNotFoundRatherThanForbidden() {
        when(notificationRepository.findByUidAndUserIdUser("ntf-other", USER_ID))
                .thenReturn(Optional.empty());

        // Ownership is in the finder, so a foreign uid is byte-identical to one that never
        // existed. A 403 would confirm which uids are real.
        assertThatThrownBy(() -> notificationService.markAsRead(USER_ID, "ntf-other"))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(notificationRepository, never()).save(any());
    }

    @Test
    void markAllAsRead_always_marksInOneStatement() {
        when(notificationRepository.markAllRead(eq(USER_ID), any())).thenReturn(4);

        assertThat(notificationService.markAllAsRead(USER_ID)).isEqualTo(4L);

        // A badge with a hundred unread behind it is one update, not a hundred saves.
        verify(notificationRepository).markAllRead(eq(USER_ID), any());
        verify(notificationRepository, never()).save(any());
    }
}
