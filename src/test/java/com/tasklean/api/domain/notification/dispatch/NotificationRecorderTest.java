package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.notification.Notification;
import com.tasklean.api.domain.notification.NotificationRepository;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.user.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

/** The in-app record: one row per recipient, each addressable on its own. */
@ExtendWith(MockitoExtension.class)
class NotificationRecorderTest {

    @Mock
    private NotificationRepository notificationRepository;

    @InjectMocks
    private NotificationRecorder notificationRecorder;

    private static User user(Long id) {
        return User.builder().idUser(id).uid("usr-" + id).build();
    }

    private static GroupMember member(Long id) {
        return GroupMember.builder()
                .idGroupMember(id)
                .uid("mbr-" + id)
                .user(user(id))
                .build();
    }

    @Test
    void recordGroupEvent_severalRecipients_givesEachRowItsOwnUid() {
        when(notificationRepository.saveAll(anyList())).thenAnswer(i -> i.getArgument(0));

        List<Notification> records = notificationRecorder.recordGroupEvent(
                List.of(member(1L), member(2L), member(3L)),
                NotificationEvent.TASK_ASSIGNED,
                NotificationContext.builder().groupUid("grp-1").build());

        // A shared uid would make marking one as read ambiguous between recipients.
        assertThat(records).extracting(Notification::getUid).doesNotHaveDuplicates().hasSize(3);
    }

    @Test
    void recordGroupEvent_always_storesTheEventAndTheOccurrenceRatherThanProse() {
        when(notificationRepository.saveAll(anyList())).thenAnswer(i -> i.getArgument(0));
        NotificationContext context = NotificationContext.builder()
                .groupUid("grp-1").taskName("Clean").build();

        Notification record = notificationRecorder.recordGroupEvent(
                List.of(member(1L)), NotificationEvent.TASK_ASSIGNED, context).getFirst();

        // The client renders the sentence, so what is stored is the snapshot it renders from.
        assertThat(record.getEvent()).isEqualTo("TASK_ASSIGNED");
        assertThat(record.getContext().taskName()).isEqualTo("Clean");
    }

    @Test
    void recordGroupEvent_targetAmongTheRecipients_marksOnlyThatRowAsAboutThem() {
        when(notificationRepository.saveAll(anyList())).thenAnswer(i -> i.getArgument(0));
        NotificationContext context = NotificationContext.builder()
                .groupUid("grp-1").targetMemberUid("mbr-2").targetName("Alice").build();

        List<Notification> records = notificationRecorder.recordGroupEvent(
                List.of(member(1L), member(2L), member(3L)),
                NotificationEvent.MEMBER_REMOVED, context);

        // The whole point: Alice reads "you were removed", the other two read "Alice was removed".
        assertThat(records)
                .extracting(Notification::getAboutRecipient)
                .containsExactly(false, true, false);
    }

    @Test
    void recordGroupEvent_eventWithNoTarget_isAboutNobody() {
        when(notificationRepository.saveAll(anyList())).thenAnswer(i -> i.getArgument(0));

        List<Notification> records = notificationRecorder.recordGroupEvent(
                List.of(member(1L), member(2L)),
                NotificationEvent.ROUND_COMPLETED,
                NotificationContext.builder().groupUid("grp-1").build());

        // A null target must match nobody rather than every recipient whose uid is also null.
        assertThat(records).extracting(Notification::getAboutRecipient).containsOnly(false);
    }

    @Test
    void recordAccountNotice_always_isAboutNobody() {
        when(notificationRepository.saveAll(anyList())).thenAnswer(i -> i.getArgument(0));

        Notification record = notificationRecorder.recordAccountNotice(
                user(1L), NotificationEvent.PASSWORD_CHANGED,
                NotificationContext.builder().build());

        // There is no group, so nothing could name a membership to compare against.
        assertThat(record.getAboutRecipient()).isFalse();
        assertThat(record.getUser().getUid()).isEqualTo("usr-1");
    }
}
