package com.tasklean.api.domain.notification.dispatch.transport;

import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.SecretCipher;
import com.tasklean.api.common.exception.NotificationHandoffException;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.NotificationHandoff;
import com.tasklean.api.domain.notification.dispatch.NotificationQueues;
import com.tasklean.api.domain.notification.dispatch.SealedMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.wire.NotificationWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.time.Duration;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AmqpNotificationPublisherTest {

    @Mock
    private RabbitTemplate rabbitTemplate;

    // Real, not mocked: what reaches the template has to be the sealed envelope, and a mock would
    // prove only that something was passed along.
    private final NotificationWire wire = new NotificationWire(new SecretCipher(
            Base64.getEncoder().encodeToString("a-test-key-exactly-32-bytes-long".getBytes()),
            "TEST_KEY"));

    private AmqpNotificationPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new AmqpNotificationPublisher(rabbitTemplate, wire, Duration.ofMillis(200));
    }

    @Test
    void publish_advisoryEvent_doesNotWaitForAConfirm() {
        publisher.publish(message(NotificationEvent.TASK_ASSIGNED));

        // No correlation means nothing to wait on: the request has already committed and a lost
        // notification is cheaper than holding the response open for the broker.
        verify(rabbitTemplate).convertAndSend(eq(NotificationQueues.EXCHANGE),
                eq(NotificationQueues.EVENTS), any(SealedMessage.class),
                any(MessagePostProcessor.class), eq(null));
    }

    @Test
    void publish_anyEvent_putsASealedEnvelopeOnTheWire() {
        publisher.publish(message(NotificationEvent.TASK_ASSIGNED));

        ArgumentCaptor<SealedMessage> captor = ArgumentCaptor.forClass(SealedMessage.class);
        verify(rabbitTemplate).convertAndSend(any(String.class), any(String.class),
                captor.capture(), any(MessagePostProcessor.class), eq(null));
        // The adapter is the boundary: above it nothing knows the wire is encrypted, below it
        // nothing readable leaves.
        assertThat(captor.getValue().data()).doesNotContain("Flat", "Alice", "Bins", "grp-1");
    }

    @Test
    void publish_essentialEventConfirmed_returnsNormally() {
        confirmWith(true, null, null);

        assertThatCode(() -> publisher.publish(message(NotificationEvent.VERIFICATION_CODE_SENT)))
                .doesNotThrowAnyException();
    }

    @Test
    void publish_essentialEventRefused_failsTheRequest() {
        confirmWith(false, "queue full", null);

        // The broker's own reason goes to the log, never to the caller: it names the queue and is
        // nothing they can act on.
        assertThatThrownBy(() -> publisher.publish(message(NotificationEvent.VERIFICATION_CODE_SENT)))
                .isInstanceOf(NotificationHandoffException.class)
                .hasMessage(ErrorMessages.NOTIFICATION_HANDOFF_FAILED)
                .hasMessageNotContaining("queue full");
    }

    @Test
    void publish_essentialEventUnroutable_failsTheRequest() {
        // The broker acks an unroutable message after returning it, so the ack alone would read as
        // success for something no queue ever received.
        confirmWith(true, null, new ReturnedMessage(
                new org.springframework.amqp.core.Message(new byte[0]), 312, "NO_ROUTE",
                NotificationQueues.EXCHANGE, NotificationQueues.EVENTS));

        assertThatThrownBy(() -> publisher.publish(message(NotificationEvent.VERIFICATION_CODE_SENT)))
                .isInstanceOf(NotificationHandoffException.class)
                .hasMessage(ErrorMessages.NOTIFICATION_HANDOFF_FAILED);
    }

    @Test
    void publish_essentialEventWithAnUnreachableBroker_failsTheRequest() {
        // The likeliest failure there is, and the one that used to escape unwrapped: the send
        // itself throws before any confirm can arrive, so the caller got a 500 rather than the
        // 503 that tells them to retry.
        doThrow(new AmqpConnectException(new java.net.ConnectException("refused")))
                .when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class),
                        any(MessagePostProcessor.class), any(CorrelationData.class));

        assertThatThrownBy(() -> publisher.publish(message(NotificationEvent.VERIFICATION_CODE_SENT)))
                .isInstanceOf(NotificationHandoffException.class)
                .hasMessage(ErrorMessages.NOTIFICATION_HANDOFF_FAILED)
                .hasCauseInstanceOf(AmqpConnectException.class);
    }

    @Test
    void publish_essentialEventNeverConfirmed_failsTheRequest() {
        // Nothing completes the future, so the wait times out rather than hanging the request.
        assertThatThrownBy(() -> publisher.publish(message(NotificationEvent.VERIFICATION_CODE_SENT)))
                .isInstanceOf(NotificationHandoffException.class)
                .hasMessage(ErrorMessages.NOTIFICATION_HANDOFF_FAILED);
    }

    @Test
    void publish_anyEvent_marksTheMessagePersistentAndCarriesItsId() throws Exception {
        NotificationMessage message = message(NotificationEvent.TASK_ASSIGNED);

        publisher.publish(message);

        ArgumentCaptor<MessagePostProcessor> captor =
                ArgumentCaptor.forClass(MessagePostProcessor.class);
        verify(rabbitTemplate).convertAndSend(any(String.class), any(String.class),
                any(SealedMessage.class), captor.capture(), eq(null));
        org.springframework.amqp.core.Message outbound =
                new org.springframework.amqp.core.Message(new byte[0], new MessageProperties());
        captor.getValue().postProcessMessage(outbound);

        assertThat(outbound.getMessageProperties().getDeliveryMode())
                .isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(outbound.getMessageProperties().getMessageId()).isEqualTo(message.id());
    }

    @Test
    void publish_advisoryEventRefusedByTheBroker_isNotSwallowedHere() {
        // The hand-off decides what a failure costs, not the adapter: this throws either way and
        // NotificationHandoff is the one place that catches it for an advisory event.
        doAnswer(invocation -> {
            throw new org.springframework.amqp.AmqpException("broker down");
        }).when(rabbitTemplate).convertAndSend(any(String.class), any(String.class),
                any(SealedMessage.class), any(MessagePostProcessor.class), eq(null));

        assertThatThrownBy(() -> publisher.publish(message(NotificationEvent.TASK_ASSIGNED)))
                .isInstanceOf(org.springframework.amqp.AmqpException.class);
        verify(rabbitTemplate, never()).convertAndSend(any(String.class), any(String.class),
                any(SealedMessage.class), any(MessagePostProcessor.class),
                any(CorrelationData.class));
    }

    private void confirmWith(boolean ack, String reason, ReturnedMessage returned) {
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(4);
            correlation.setReturned(returned);
            correlation.getFuture().complete(new CorrelationData.Confirm(ack, reason));
            return null;
        }).when(rabbitTemplate).convertAndSend(any(String.class), any(String.class),
                any(SealedMessage.class), any(MessagePostProcessor.class),
                any(CorrelationData.class));
    }

    private NotificationMessage message(NotificationEvent event) {
        return NotificationMessage.of(event, NotificationContext.builder()
                .groupUid("grp-1").groupName("Flat")
                .actorMemberUid("gm-1").actorName("Alice")
                .taskUid("tsk-1").taskName("Bins")
                .targetMemberUid("gm-2").targetName("Bob")
                .build());
    }
}
