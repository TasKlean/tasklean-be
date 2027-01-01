package com.tasklean.api.config;

import com.tasklean.api.common.SecretCipher;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.message.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.NotificationQueues;
import com.tasklean.api.domain.notification.dispatch.SealedMessage;
import com.tasklean.api.domain.notification.dispatch.wire.NotificationWire;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.MessageConverter;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Base64;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class NotificationTopologyConfigTest {

    private static final int SEVEN_DAYS_IN_MILLIS = 7 * 24 * 60 * 60 * 1000;
    private static final int TWELVE_HOURS_IN_MILLIS = 12 * 60 * 60 * 1000;

    private final NotificationTopologyConfig config = new NotificationTopologyConfig();

    private final NotificationWire wire = new NotificationWire(new SecretCipher(
            Base64.getEncoder().encodeToString("a-test-key-exactly-32-bytes-long".getBytes()),
            "TEST_KEY"));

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
    void notificationTopology_aChannelQueue_expiresNewsButTheDispatchersInputDoesNot() {
        Declarables topology = config.notificationTopology();

        // A sender down since yesterday should not then deliver yesterday's news; the in-app
        // record is already written, so letting the message go loses nothing.
        assertThat(queue(topology, NotificationQueues.TRANSACTIONAL_EMAIL).getArguments())
                .containsEntry("x-message-ttl", TWELVE_HOURS_IN_MILLIS);
        assertThat(queue(topology, NotificationQueues.ACCOUNT_EMAIL).getArguments())
                .containsEntry("x-message-ttl", TWELVE_HOURS_IN_MILLIS);
        assertThat(queue(topology, NotificationQueues.PUSH).getArguments())
                .containsEntry("x-message-ttl", TWELVE_HOURS_IN_MILLIS);
        // The dispatcher's input is work to do, not news to deliver: expiring it would throw
        // away a notification before anything had decided who it was even for.
        assertThat(queue(topology, NotificationQueues.EVENTS).getArguments())
                .doesNotContainKey("x-message-ttl");
    }

    @Test
    void notificationTopology_everyDeadLetterQueue_isBoundedAndDropsItsOldestFirst() {
        Declarables topology = config.notificationTopology();

        // Nothing consumes a dead-letter queue, so unbounded it keeps a parked message for ever -
        // and a parked message is the one most likely to be carrying a credential.
        assertThat(deadLetterQueues(topology)).allSatisfy(queue -> assertThat(queue.getArguments())
                .as("%s must be bounded", queue.getName())
                .containsEntry("x-message-ttl", SEVEN_DAYS_IN_MILLIS)
                // Dropping the oldest, so a flood of stale failures cannot stop a fresh one
                // parking - which is the one anybody is going to look at.
                .containsEntry("x-overflow", "drop-head"));
    }

    @Test
    void notificationTopology_theDispatchersDeadLetterQueue_isCappedHigherThanAChannels() {
        Declarables topology = config.notificationTopology();

        // Everything passes through notification.events first, so a failure there parks every
        // notification in the system while a channel failure parks only that channel's share.
        assertThat(queue(topology, NotificationQueues.deadLetterOf(NotificationQueues.EVENTS))
                .getArguments()).containsEntry("x-max-length", 20_000L);
        assertThat(queue(topology, NotificationQueues.deadLetterOf(NotificationQueues.PUSH))
                .getArguments()).containsEntry("x-max-length", 5_000L);
    }

    @Test
    void notificationTopology_noDeadLetterQueue_deadLettersAnywhereItself() {
        Declarables topology = config.notificationTopology();

        // With a TTL, one that dead-lettered would park its own expiries back into itself, for
        // ever. An expired message is simply gone, which is the point of bounding it.
        assertThat(deadLetterQueues(topology)).allSatisfy(queue -> assertThat(queue.getArguments())
                .as("%s must not dead-letter", queue.getName())
                .doesNotContainKey("x-dead-letter-exchange"));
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
    void notificationMessageConverter_aSealedContextCarryingADate_survivesTheRoundTrip() {
        MessageConverter converter = config.notificationMessageConverter();
        NotificationMessage original = NotificationMessage.of(NotificationEvent.TASK_DUE_SOON,
                NotificationContext.builder()
                        .groupUid("grp-1").groupName("Flat")
                        .taskUid("tsk-1").taskName("Bins")
                        .dueDate(LocalDate.of(2026, 3, 1))
                        .dueTime(LocalTime.of(18, 30))
                        .dueZone("Europe/Ljubljana")
                        .stakeMemberUids(Set.of("gm-1"))
                        .build());

        // Both halves at once, because separately each looks fine: the envelope has to survive a
        // converter whose trusted packages name exactly one class, and the date inside it has to
        // survive a mapper with no modules registered. jackson-datatype-jsr310 is not on the
        // classpath, so the wrong one writes the date and then cannot read it back - once it is
        // already on a queue.
        Message onTheWire = converter.toMessage(wire.seal(original), new MessageProperties());
        assertThatCode(() -> converter.fromMessage(onTheWire)).doesNotThrowAnyException();
        assertThat(wire.open((SealedMessage) converter.fromMessage(onTheWire))).isEqualTo(original);
    }

    private Queue queue(Declarables topology, String name) {
        return topology.getDeclarablesByType(Queue.class).stream()
                .filter(q -> q.getName().equals(name)).findFirst().orElseThrow();
    }

    private List<Queue> deadLetterQueues(Declarables topology) {
        return topology.getDeclarablesByType(Queue.class).stream()
                .filter(q -> q.getName().endsWith(NotificationQueues.DLQ_SUFFIX)).toList();
    }
}
