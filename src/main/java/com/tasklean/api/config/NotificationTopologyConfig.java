package com.tasklean.api.config;

import com.tasklean.api.domain.notification.dispatch.NotificationQueues;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.DefaultJacksonJavaTypeMapper;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The broker's topology, declared in code so a fresh broker needs no manual setup and every
 * environment ends up with the same exchanges, queues and dead-letter queues.
 */
@Configuration
@ConditionalOnProperty(name = "notifications.transport", havingValue = "amqp", matchIfMissing = true)
public class NotificationTopologyConfig {

    /**
     * How long a parked message is kept. Days rather than hours, so a weekend does not lose one, and
     * not longer because a parked message is the one most likely to be carrying a credential.
     */
    private static final Duration PARKED_MESSAGE_TTL = Duration.ofDays(7);

    /**
     * How long a notification waits on a channel queue before it is no longer worth sending. A
     * sender that has been down since yesterday should not then deliver yesterday's news; the
     * in-app record is already written, so nothing is lost by letting the message go. Only the
     * channel queues carry it - the dispatcher's input is work to do, not news to deliver.
     */
    private static final Duration UNDELIVERED_MESSAGE_TTL = Duration.ofHours(12);

    /** How many a channel's parked messages may reach before the oldest start being dropped. */
    private static final long CHANNEL_DLQ_MAX_LENGTH = 5_000L;

    /**
     * The same cap for the dispatcher's queue, four times over. Everything passes through
     * {@code notification.events} first, so a failure here parks every notification in the system
     * while a channel failure parks only that channel's share - and it is the likelier failure, the
     * dispatcher doing the reads, the resolution and the inserts where a sender only sends. A hop-1
     * message is also the smaller of the two, carrying no recipient.
     */
    private static final long EVENTS_DLQ_MAX_LENGTH = 20_000L;

    private static final List<String> QUEUES = List.of(
            NotificationQueues.EVENTS,
            NotificationQueues.TRANSACTIONAL_EMAIL,
            NotificationQueues.ACCOUNT_EMAIL,
            NotificationQueues.PUSH);

    /**
     * Every exchange, queue, dead-letter queue and binding, declared as one set.
     *
     * <p>Durable throughout, so a broker restart loses nothing. Each queue dead-letters to its own
     * named queue rather than a shared one: a parked message has to say which queue gave up on it,
     * and a single bucket would mix a failed push in with a failed email.
     *
     * <p>A dead-letter queue is bounded. Changing those bounds means the queue must be deleted on
     * any broker that already holds it: Rabbit answers a redeclaration whose arguments differ with
     * {@code PRECONDITION_FAILED}, and - verified, not assumed - the application still starts, the
     * listener still attaches and notifications still flow. Only the bound is quietly missing. So
     * the thing to check after changing one is the startup log, not whether the app came up.
     *
     * @return the declarations, applied on startup
     */
    @Bean
    public Declarables notificationTopology() {
        List<Declarable> declarables = new ArrayList<>();
        declarables.add(new TopicExchange(NotificationQueues.EXCHANGE, true, false));
        declarables.add(new TopicExchange(NotificationQueues.DEAD_LETTER_EXCHANGE, true, false));

        for (String name : QUEUES) {
            String dlq = NotificationQueues.deadLetterOf(name);
            // The routing key a parked message carries is the dead-letter queue's own name, so one
            // dead-letter exchange can serve every queue without their failures mixing.
            QueueBuilder queue = QueueBuilder.durable(name)
                    .deadLetterExchange(NotificationQueues.DEAD_LETTER_EXCHANGE)
                    .deadLetterRoutingKey(dlq);
            if (!NotificationQueues.EVENTS.equals(name)) {
                // An expiry dead-letters like any other failure, so a channel's dead-letter queue
                // now holds stale news beside genuine failures. That is what drop-head is for.
                queue.ttl((int) UNDELIVERED_MESSAGE_TTL.toMillis());
            }
            declarables.add(queue.build());
            declarables.add(QueueBuilder.durable(dlq)
                    // Bounded, because nothing consumes a dead-letter queue: unbounded, a parked
                    // message nobody came for is kept for ever. Dropping the oldest rather than
                    // refusing new ones, so a flood of stale failures cannot stop a fresh one
                    // parking - which is the failure anybody is actually going to look at.
                    .ttl((int) PARKED_MESSAGE_TTL.toMillis())
                    .maxLength(NotificationQueues.EVENTS.equals(name)
                            ? EVENTS_DLQ_MAX_LENGTH : CHANNEL_DLQ_MAX_LENGTH)
                    .overflow(QueueBuilder.Overflow.dropHead)
                    // Deliberately no dead-letter exchange of its own. With a TTL, one would park
                    // its own expiries back into itself, for ever. An expired message is simply
                    // gone, which is the point of bounding it.
                    .build());
            declarables.add(binding(NotificationQueues.EXCHANGE, name, name));
            declarables.add(binding(NotificationQueues.DEAD_LETTER_EXCHANGE, dlq, dlq));
        }

        return new Declarables(declarables);
    }

    /**
     * The converter every message is written and read with.
     *
     * <p>Pinned to Jackson 3 rather than left to autoconfiguration: a notification's context
     * carries a {@code LocalDateTime}, {@code jackson-datatype-jsr310} is not on the classpath, and
     * the deprecated Jackson 2 converter would write such a message and then fail to read it back.
     * The same reason {@code hibernate.type.json_format_mapper} is pinned.
     *
     * @return the message converter
     */
    @Bean
    public MessageConverter notificationMessageConverter() {
        JacksonJsonMessageConverter converter =
                new JacksonJsonMessageConverter(JsonMapper.builder().build());
        // A message names the class it should become, and trusting "*" would turn one into a
        // request to construct any class on the classpath. The default trusts neither of ours.
        DefaultJacksonJavaTypeMapper typeMapper = new DefaultJacksonJavaTypeMapper();
        // One package, and only because SealedMessage is in it: now that every queue carries the
        // same envelope, that is the only class a header ever names. A payload is read into a type
        // this code chose, not one the message asked for.
        typeMapper.setTrustedPackages("com.tasklean.api.domain.notification.dispatch");
        converter.setJavaTypeMapper(typeMapper);
        return converter;
    }

    private Binding binding(String exchange, String queue, String routingKey) {
        return BindingBuilder.bind(new Queue(queue)).to(new TopicExchange(exchange)).with(routingKey);
    }
}
