package com.tasklean.api.domain.notification.dispatch.transport;

import com.tasklean.api.common.SecretCipher;
import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.NotificationQueues;
import com.tasklean.api.domain.notification.dispatch.SealedMessage;
import com.tasklean.api.domain.notification.dispatch.message.AccountEmailMessage;
import com.tasklean.api.domain.notification.dispatch.message.AccountNotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.ChannelMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationRecipient;
import com.tasklean.api.domain.notification.dispatch.message.PushMessage;
import com.tasklean.api.domain.notification.dispatch.message.WebPushSubscription;
import com.tasklean.api.domain.notification.dispatch.wire.NotificationWire;
import com.tasklean.api.domain.usersettings.AppLocale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AmqpChannelHandoffTest {

    @Mock
    private RabbitTemplate rabbitTemplate;

    // Real, not mocked: what reaches the template has to be the sealed envelope, and a mock would
    // prove only that something was passed along.
    private final NotificationWire wire = new NotificationWire(new SecretCipher(
            Base64.getEncoder().encodeToString("a-test-key-exactly-32-bytes-long".getBytes()),
            "TEST_KEY"));

    private AmqpChannelHandoff handoff;

    @BeforeEach
    void setUp() {
        handoff = new AmqpChannelHandoff(rabbitTemplate, wire);
    }

    @Test
    void handOff_emailChannel_publishesSealedToTheTransactionalQueue() {
        handoff.handOff(NotificationChannel.EMAIL, channelMessage());

        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(rabbitTemplate).convertAndSend(eq(NotificationQueues.EXCHANGE),
                eq(NotificationQueues.TRANSACTIONAL_EMAIL), body.capture(),
                any(MessagePostProcessor.class));
        // Nothing but the id and the event may be readable on a queue.
        assertThat(body.getValue()).isInstanceOf(SealedMessage.class);
        assertThat(((SealedMessage) body.getValue()).event())
                .isEqualTo(NotificationEvent.TASK_ASSIGNED);
    }

    @Test
    void handOff_pushChannel_publishesSealedToThePushQueue() {
        handoff.handOff(NotificationChannel.PUSH, channelMessage());

        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(rabbitTemplate).convertAndSend(eq(NotificationQueues.EXCHANGE),
                eq(NotificationQueues.PUSH), body.capture(), any(MessagePostProcessor.class));
        assertThat(body.getValue()).isInstanceOf(SealedMessage.class);
    }

    @Test
    void handOff_aResolvedPush_isKeyedByTheSendRatherThanTheOccurrence() {
        // This is the call the per-subscription fan-out makes, so one notification arrives here
        // once per signed-in device. The occurrence's id alone could not say which copy parked.
        ChannelMessage message = channelMessage();

        handoff.handOff(PushMessage.of(message,
                new WebPushSubscription("sub-1", "https://push.example.com/abc", "k", "a"),
                "https://app.tasklean.com/settings/notifications"));

        ArgumentCaptor<MessagePostProcessor> processor =
                ArgumentCaptor.forClass(MessagePostProcessor.class);
        verify(rabbitTemplate).convertAndSend(eq(NotificationQueues.EXCHANGE),
                eq(NotificationQueues.PUSH), any(Object.class), processor.capture());
        Message outbound = processor.getValue()
                .postProcessMessage(new Message(new byte[0], new MessageProperties()));
        assertThat(outbound.getMessageProperties().getMessageId())
                .isEqualTo(message.id() + ":sub-1");
    }

    @Test
    void handOff_accountEmail_publishesToItsOwnQueueAndNeverTheSharedOne() {
        handoff.handOff(AccountEmailMessage.of(
                AccountNotificationMessage.of(NotificationEvent.VERIFICATION_CODE_SENT, "usr-1",
                        NotificationContext.builder().build(), "123456"),
                recipient(), NotificationContext.builder().build()));

        // Its own queue, because this is the only message that may carry a credential.
        verify(rabbitTemplate).convertAndSend(eq(NotificationQueues.EXCHANGE),
                eq(NotificationQueues.ACCOUNT_EMAIL), any(Object.class),
                any(MessagePostProcessor.class));
        verify(rabbitTemplate, never()).convertAndSend(anyString(),
                eq(NotificationQueues.TRANSACTIONAL_EMAIL), any(Object.class),
                any(MessagePostProcessor.class));
    }

    @Test
    void handOff_anyMessage_isPersistentAndCarriesItsId() {
        ChannelMessage message = channelMessage();

        handoff.handOff(NotificationChannel.EMAIL, message);

        ArgumentCaptor<MessagePostProcessor> processor =
                ArgumentCaptor.forClass(MessagePostProcessor.class);
        verify(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class),
                processor.capture());
        Message outbound = processor.getValue()
                .postProcessMessage(new Message(new byte[0], new MessageProperties()));
        // Persistent, or a broker restart loses it; the id is what both sides log and a replay
        // tool selects on.
        assertThat(outbound.getMessageProperties().getDeliveryMode())
                .isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(outbound.getMessageProperties().getMessageId()).isEqualTo(message.id());
    }

    private ChannelMessage channelMessage() {
        return ChannelMessage.of(
                NotificationMessage.of(NotificationEvent.TASK_ASSIGNED,
                        NotificationContext.builder().groupUid("grp-1").taskUid("tsk-1").build()),
                recipient(),
                NotificationContext.builder().groupUid("grp-1").taskUid("tsk-1").build());
    }

    private NotificationRecipient recipient() {
        return new NotificationRecipient("usr-1", "mem-1", "someone@example.com", AppLocale.EN,
                "Europe/Ljubljana");
    }
}
