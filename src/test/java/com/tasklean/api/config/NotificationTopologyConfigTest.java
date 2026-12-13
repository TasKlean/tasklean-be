package com.tasklean.api.config;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.NotificationQueues;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.MessageConverter;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class NotificationTopologyConfigTest {

    private final NotificationTopologyConfig config = new NotificationTopologyConfig();

    @Test
    void notificationTopology_everyQueue_isDurableAndHasItsOwnDeadLetterQueue() {
        Declarables topology = config.notificationTopology();

        List<Queue> queues = topology.getDeclarablesByType(Queue.class);
        assertThat(queues).allSatisfy(queue -> assertThat(queue.isDurable())
                .as("%s must survive a broker restart", queue.getName()).isTrue());
        assertThat(queues).extracting(Queue::getName).containsExactlyInAnyOrder(
                NotificationQueues.EVENTS,
                NotificationQueues.TRANSACTIONAL_EMAIL,
                NotificationQueues.ACCOUNT_EMAIL,
                NotificationQueues.PUSH,
                NotificationQueues.deadLetterOf(NotificationQueues.EVENTS),
                NotificationQueues.deadLetterOf(NotificationQueues.TRANSACTIONAL_EMAIL),
                NotificationQueues.deadLetterOf(NotificationQueues.ACCOUNT_EMAIL),
                NotificationQueues.deadLetterOf(NotificationQueues.PUSH));
    }

    @Test
    void notificationTopology_aWorkingQueue_parksItsFailuresUnderItsOwnName() {
        Declarables topology = config.notificationTopology();

        Queue events = topology.getDeclarablesByType(Queue.class).stream()
                .filter(q -> q.getName().equals(NotificationQueues.EVENTS))
                .findFirst().orElseThrow();

        // One dead-letter exchange serves every queue, so the routing key is what keeps a failed
        // push out of the email queue's parked messages.
        assertThat(events.getArguments())
                .containsEntry("x-dead-letter-exchange", NotificationQueues.DEAD_LETTER_EXCHANGE)
                .containsEntry("x-dead-letter-routing-key",
                        NotificationQueues.deadLetterOf(NotificationQueues.EVENTS));
    }

    @Test
    void notificationTopology_everyExchangeAndBinding_isDeclared() {
        Declarables topology = config.notificationTopology();

        assertThat(topology.getDeclarablesByType(TopicExchange.class))
                .extracting(TopicExchange::getName)
                .containsExactlyInAnyOrder(NotificationQueues.EXCHANGE,
                        NotificationQueues.DEAD_LETTER_EXCHANGE);
        // A binding per queue, or a published message would route to nothing and come straight back.
        assertThat(topology.getDeclarablesByType(Binding.class)).hasSize(8);
    }

    @Test
    void notificationMessageConverter_aContextCarryingADate_survivesTheRoundTrip() {
        MessageConverter converter = config.notificationMessageConverter();
        NotificationMessage original = NotificationMessage.of(NotificationEvent.TASK_DUE_SOON,
                NotificationContext.builder()
                        .groupUid("grp-1").groupName("Flat")
                        .taskUid("tsk-1").taskName("Bins")
                        .dueDate(LocalDateTime.of(2026, 3, 1, 18, 30))
                        .stakeMemberUids(Set.of("gm-1"))
                        .build());

        // Why the converter is pinned: jackson-datatype-jsr310 is not on the classpath, so the
        // Jackson 2 one writes a date and then cannot read it back, once it is already on a queue.
        Message wire = converter.toMessage(original, new org.springframework.amqp.core.MessageProperties());
        assertThatCode(() -> converter.fromMessage(wire)).doesNotThrowAnyException();
        assertThat(converter.fromMessage(wire)).isEqualTo(original);
    }
}
