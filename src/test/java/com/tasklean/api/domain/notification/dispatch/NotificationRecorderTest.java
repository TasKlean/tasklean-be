package com.tasklean.api.domain.notification.dispatch;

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

    @Test
    void record_severalRecipients_givesEachRowItsOwnUid() {
        when(notificationRepository.saveAll(anyList())).thenAnswer(i -> i.getArgument(0));

        List<Notification> records = notificationRecorder.record(
                List.of(user(1L), user(2L), user(3L)),
                NotificationEvent.TASK_ASSIGNED,
                NotificationContext.builder().groupUid("grp-1").build());

        // A shared uid would make marking one as read ambiguous between recipients.
        assertThat(records).extracting(Notification::getUid).doesNotHaveDuplicates().hasSize(3);
    }

    @Test
    void record_always_storesTheEventAndTheOccurrenceRatherThanProse() {
        when(notificationRepository.saveAll(anyList())).thenAnswer(i -> i.getArgument(0));
        NotificationContext context = NotificationContext.builder()
                .groupUid("grp-1").taskName("Clean").build();

        Notification record = notificationRecorder.record(
                List.of(user(1L)), NotificationEvent.TASK_ASSIGNED, context).getFirst();

        // The client renders the sentence, so what is stored is the snapshot it renders from.
        assertThat(record.getEvent()).isEqualTo("TASK_ASSIGNED");
        assertThat(record.getContext().taskName()).isEqualTo("Clean");
    }
}
