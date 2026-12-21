package com.tasklean.api.domain.notification.dispatch.message;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationMessageTest {

    @Test
    void of_twoIdenticalOccurrences_getDifferentIds() {
        NotificationContext context = NotificationContext.builder()
                .groupUid("grp-1").groupName("Flat")
                .actorMemberUid("gm-1").actorName("Alice")
                .taskUid("tsk-1").taskName("Bins")
                .targetMemberUid("gm-2").targetName("Bob")
                .build();

        NotificationMessage first = NotificationMessage.of(NotificationEvent.TASK_ASSIGNED, context);
        NotificationMessage second = NotificationMessage.of(NotificationEvent.TASK_ASSIGNED, context);

        // The whole point of the id: assigning the same task to the same person twice is a real
        // pair of events, and without it the second is indistinguishable from a redelivery.
        assertThat(first.id()).isNotEqualTo(second.id());
    }
}
