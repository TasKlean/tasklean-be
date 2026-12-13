package com.tasklean.api.domain.notification.catalog;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The register for the event catalog. Every rule here is one a row can break silently: a recipient
 * rule with nothing to resolve it against would simply reach nobody, and a default on a channel
 * the event cannot use would never take effect. The build is the only place that catches either.
 */
class NotificationEventTest {

    @Test
    void stakeRecipients_alwaysDeclareStakeContext() {
        List<NotificationEvent> broken = Arrays.stream(NotificationEvent.values())
                .filter(event -> event.getRecipients().contains(RecipientRule.STAKE))
                .filter(event -> !event.getContext().contains(ContextField.STAKE))
                .toList();

        assertThat(broken)
                .as("a stake rule resolves against the context's stake memberships, so an event "
                        + "declaring the rule without the field reaches nobody")
                .isEmpty();
    }

    @Test
    void selfRecipients_alwaysDeclareTargetContext() {
        List<NotificationEvent> broken = Arrays.stream(NotificationEvent.values())
                .filter(NotificationEvent::isConfigurable)
                .filter(event -> event.getRecipients().contains(RecipientRule.SELF)
                        || event.getRecipients().contains(RecipientRule.SELF_ELSE_GROUP))
                .filter(event -> !event.getContext().contains(ContextField.TARGET))
                .toList();

        assertThat(broken).isEmpty();
    }

    @Test
    void configurableEvents_alwaysCarryTheGroup() {
        List<NotificationEvent> broken = Arrays.stream(NotificationEvent.values())
                .filter(NotificationEvent::isConfigurable)
                .filter(event -> !event.getContext().contains(ContextField.GROUP))
                .toList();

        assertThat(broken)
                .as("a group override is resolved per membership, so every configurable event "
                        + "has to say which group it belongs to")
                .isEmpty();
    }

    @Test
    void defaultChannels_areAlwaysEligible() {
        List<NotificationEvent> broken = Arrays.stream(NotificationEvent.values())
                .filter(event -> !event.getEligibleChannels().containsAll(event.getDefaultChannels()))
                .toList();

        assertThat(broken).isEmpty();
    }

    @Test
    void accountEvents_areNeverConfigurableAndEmailOnly() {
        Arrays.stream(NotificationEvent.values())
                .filter(event -> event.getNotificationClass() == NotificationClass.ACCOUNT)
                .forEach(event -> {
                    assertThat(event.isConfigurable()).isFalse();
                    assertThat(event.getEligibleChannels())
                            .containsExactly(NotificationChannel.EMAIL);
                    assertThat(event.getRecipients()).containsExactly(RecipientRule.SELF);
                    assertThat(event.getEntity()).isEqualTo(NotificationEntityType.ACCOUNT);
                });
    }

    @Test
    void configurableEvents_neverFailTheRequestThatRaisedThem() {
        List<NotificationEvent> broken = Arrays.stream(NotificationEvent.values())
                .filter(NotificationEvent::isConfigurable)
                .filter(NotificationEvent::isFailsRequest)
                .toList();

        assertThat(broken)
                .as("the task was already saved; a group notice cannot undo it")
                .isEmpty();
    }

    @Test
    void actorSuppression_isTheRuleAndTaskReleasedIsTheOnlyException() {
        List<NotificationEvent> exceptions = Arrays.stream(NotificationEvent.values())
                .filter(NotificationEvent::isConfigurable)
                .filter(NotificationEvent::isIncludeActor)
                .toList();

        assertThat(exceptions)
                .as("checked against the whole catalog: only a task coming loose is about a side "
                        + "effect its actor did not ask for")
                .containsExactly(NotificationEvent.TASK_RELEASED);
    }

    @Test
    void theEntityLevel_coversOnlySubjectsThatHaveConfigurableEvents() {
        List<NotificationEntityType> configurable = Arrays.stream(NotificationEvent.values())
                .filter(NotificationEvent::isConfigurable)
                .map(NotificationEvent::getEntity)
                .distinct()
                .toList();

        assertThat(configurable).containsExactlyInAnyOrder(
                NotificationEntityType.TASK,
                NotificationEntityType.TASK_COMPLETION,
                NotificationEntityType.GROUP,
                NotificationEntityType.GROUP_MEMBER);
    }

    @Test
    void find_unknownName_isEmptyRatherThanThrowing() {
        assertThat(NotificationEvent.find("TASK_REMINDER")).isEmpty();
        assertThat(NotificationEvent.find(null)).isEmpty();
        assertThat(NotificationEvent.find("TASK_ASSIGNED"))
                .contains(NotificationEvent.TASK_ASSIGNED);
    }
}
