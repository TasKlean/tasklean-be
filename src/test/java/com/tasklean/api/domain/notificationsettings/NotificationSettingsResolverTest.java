package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.catalog.NotificationEntityType;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The precedence matrix: three nested levels of override, the catalog default underneath them,
 * and a group silence that beats all of it.
 */
class NotificationSettingsResolverTest {

    private final NotificationSettingsResolver resolver = new NotificationSettingsResolver();

    private static ChannelOverride onEmail(boolean enabled) {
        return new ChannelOverride(enabled, null);
    }

    private static ChannelOverride onPush(boolean enabled) {
        return new ChannelOverride(null, enabled);
    }

    private boolean email(NotificationEvent event, NotificationOverrides overrides) {
        return resolver.isEnabled(event, NotificationChannel.EMAIL, overrides, Set.of());
    }

    private boolean push(NotificationEvent event, NotificationOverrides overrides) {
        return resolver.isEnabled(event, NotificationChannel.PUSH, overrides, Set.of());
    }

    @Test
    void isEnabled_noOverrides_fallsBackToTheCatalogDefault() {
        // One channel on and one off, both straight from the catalog, so the fallback is shown
        // to answer either way rather than always true.
        assertThat(push(NotificationEvent.TASK_ASSIGNED, null)).isTrue();
        assertThat(email(NotificationEvent.TASK_ASSIGNED, null)).isFalse();
    }

    @Test
    void isEnabled_channelOverride_appliesToEveryEventOnThatChannel() {
        NotificationOverrides overrides =
                new NotificationOverrides(onPush(false), null, null);

        assertThat(push(NotificationEvent.TASK_ASSIGNED, overrides)).isFalse();
        assertThat(push(NotificationEvent.ROUND_MISSED, overrides)).isFalse();
    }

    @Test
    void isEnabled_channelOverride_leavesTheOtherChannelAlone() {
        NotificationOverrides overrides =
                new NotificationOverrides(onEmail(true), null, null);

        assertThat(email(NotificationEvent.TASK_CLAIMED, overrides)).isTrue();
        // Compared against the catalog rather than a literal: this asserts the untouched channel
        // is left at its default, whatever that default happens to be.
        assertThat(push(NotificationEvent.TASK_CLAIMED, overrides)).isEqualTo(
                NotificationEvent.TASK_CLAIMED.getDefaultChannels()
                        .contains(NotificationChannel.PUSH));
    }

    @Test
    void isEnabled_entityOverride_beatsTheChannelOverride() {
        NotificationOverrides overrides = new NotificationOverrides(
                onEmail(false),
                Map.of(NotificationEntityType.TASK.name(), onEmail(true)),
                null);

        assertThat(email(NotificationEvent.TASK_ASSIGNED, overrides)).isTrue();
        assertThat(email(NotificationEvent.ROUND_COMPLETED, overrides))
                .as("a different subject still follows the channel-wide override")
                .isFalse();
    }

    @Test
    void isEnabled_eventOverride_beatsBothBroaderLevels() {
        NotificationOverrides overrides = new NotificationOverrides(
                onEmail(false),
                Map.of(NotificationEntityType.TASK.name(), onEmail(false)),
                Map.of(NotificationEvent.TASK_ASSIGNED.name(), onEmail(true)));

        assertThat(email(NotificationEvent.TASK_ASSIGNED, overrides))
                .as("the most specific choice a user saved is the one that decides")
                .isTrue();
        assertThat(email(NotificationEvent.TASK_CLAIMED, overrides)).isFalse();
    }

    @Test
    void isEnabled_broaderOverrideIsNotAVeto_onlyALessSpecificAnswer() {
        NotificationOverrides overrides = new NotificationOverrides(
                onPush(false), null,
                Map.of(NotificationEvent.TASK_CLAIMED.name(), onPush(true)));

        assertThat(push(NotificationEvent.TASK_CLAIMED, overrides))
                .as("switching one event back on has to work even with the channel off")
                .isTrue();
    }

    @Test
    void isEnabled_groupMute_beatsEveryAccountOverride() {
        NotificationOverrides overrides = new NotificationOverrides(
                null, null, Map.of(NotificationEvent.TASK_ASSIGNED.name(), onPush(true)));

        boolean enabled = resolver.isEnabled(NotificationEvent.TASK_ASSIGNED,
                NotificationChannel.PUSH, overrides, Set.of("TASK_ASSIGNED"));

        assertThat(enabled)
                .as("a group choice may only narrow what the account allows")
                .isFalse();
    }

    @Test
    void isEnabled_groupMute_leavesOtherEventsAlone() {
        boolean enabled = resolver.isEnabled(NotificationEvent.TASK_ASSIGNED,
                NotificationChannel.PUSH, null, Set.of("ROUND_COMPLETED"));

        assertThat(enabled).isTrue();
    }

    @Test
    void isEnabled_accountNotice_isDeliveredWhateverIsSaved() {
        NotificationOverrides overrides =
                new NotificationOverrides(onEmail(false), null, null);

        boolean enabled = resolver.isEnabled(NotificationEvent.PASSWORD_CHANGED,
                NotificationChannel.EMAIL, overrides, Set.of("PASSWORD_CHANGED"));

        assertThat(enabled)
                .as("a security notice is not a setting, so neither a channel override nor a "
                        + "silence can stop it")
                .isTrue();
    }

    @Test
    void isEnabled_channelTheEventCannotUse_isNeverEnabled() {
        NotificationOverrides overrides = new NotificationOverrides(
                null, null, Map.of(NotificationEvent.PASSWORD_CHANGED.name(), onPush(true)));

        boolean enabled = resolver.isEnabled(NotificationEvent.PASSWORD_CHANGED,
                NotificationChannel.PUSH, overrides, Set.of());

        assertThat(enabled)
                .as("an account notice is email only, so a push override on it means nothing")
                .isFalse();
    }

    @Test
    void isEnabled_overrideForAnotherChannel_isIgnored() {
        NotificationOverrides overrides = new NotificationOverrides(
                null, null, Map.of(NotificationEvent.TASK_ASSIGNED.name(), onEmail(false)));

        assertThat(push(NotificationEvent.TASK_ASSIGNED, overrides)).isTrue();
    }

    @Test
    void isEnabled_documentHoldingARetiredEventName_ignoresIt() {
        NotificationOverrides overrides = new NotificationOverrides(
                null, null, Map.of("AN_EVENT_THE_CATALOG_DROPPED", onPush(false)));

        assertThat(push(NotificationEvent.TASK_ASSIGNED, overrides))
                .as("a name the catalog no longer has decides nothing, rather than failing a send")
                .isTrue();
    }
}
