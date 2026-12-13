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

import java.util.ArrayList;
import java.util.List;

/**
 * The broker's topology, declared in code so a fresh broker needs no manual setup and every
 * environment ends up with the same exchanges, queues and dead-letter queues.
 */
@Configuration
@ConditionalOnProperty(name = "notifications.transport", havingValue = "amqp", matchIfMissing = true)
public class NotificationTopologyConfig {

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
            declarables.add(QueueBuilder.durable(name)
                    .deadLetterExchange(NotificationQueues.DEAD_LETTER_EXCHANGE)
                    .deadLetterRoutingKey(dlq)
                    .build());
            declarables.add(QueueBuilder.durable(dlq).build());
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
        typeMapper.setTrustedPackages(
                "com.tasklean.api.domain.notification.dispatch",
                "com.tasklean.api.domain.notification.catalog");
        converter.setJavaTypeMapper(typeMapper);
        return converter;
    }

    private Binding binding(String exchange, String queue, String routingKey) {
        return BindingBuilder.bind(new Queue(queue)).to(new TopicExchange(exchange)).with(routingKey);
    }
}
