package com.tasklean.api.domain.notification.dispatch.wire;

import com.tasklean.api.common.SecretCipher;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.SealedMessage;
import com.tasklean.api.domain.notification.dispatch.message.AccountEmailMessage;
import com.tasklean.api.domain.notification.dispatch.message.AccountNotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.ChannelMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationRecipient;
import com.tasklean.api.domain.notification.dispatch.message.PushMessage;
import com.tasklean.api.domain.notification.dispatch.message.PushRecipient;
import com.tasklean.api.domain.notification.dispatch.message.WebPushSubscription;
import com.tasklean.api.domain.task.RecurrenceType;
import com.tasklean.api.domain.usersettings.AppLocale;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Base64;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What a queue is allowed to hold. The cipher has its own tests; what matters here is that nothing
 * but the occurrence's id and the event name survives sealing, and that what comes back out is what
 * went in.
 */
class NotificationWireTest {

    private static final String KEY = Base64.getEncoder()
            .encodeToString("a-test-key-exactly-32-bytes-long".getBytes());
    private static final String OTHER_KEY = Base64.getEncoder()
            .encodeToString("another-key-exactly-32-bytes-ok!".getBytes());

    private static final String ZONE = "Europe/Ljubljana";
    private static final String SETTINGS_URL = "https://app.tasklean.com/settings/notifications";

    private final NotificationWire wire = new NotificationWire(new SecretCipher(KEY, "TEST_KEY"));

    // --- what the broker can read ---

    @Test
    void seal_aGroupEvent_leavesOnlyTheIdAndTheEventReadable() {
        NotificationMessage message = groupEvent();

        SealedMessage sealed = wire.seal(message);

        assertThat(sealed.id()).isEqualTo(message.id());
        assertThat(sealed.event()).isEqualTo(NotificationEvent.TASK_ASSIGNED);
        // Everything a dead-letter queue would otherwise hold in the clear, for as long as nobody
        // comes for it: the names, the people, the task.
        assertThat(sealed.data())
                .doesNotContain("Apartment 4B", "Alice", "Bob", "Take the bins out", "grp-1");
    }

    @Test
    void seal_anAccountNotice_leavesNeitherTheAddressNorTheCredentialReadable() {
        SealedMessage sealed = wire.seal(AccountNotificationMessage.of(
                NotificationEvent.PASSWORD_RESET_LINK, "usr-1",
                NotificationContext.builder().deviceName("Chrome on Windows")
                        .ipAddress("203.0.113.7").build(),
                "the-raw-reset-token"));

        // The stored copy of a reset token is hashed, so the message is its only plaintext home.
        assertThat(sealed.data())
                .doesNotContain("the-raw-reset-token", "203.0.113.7", "Chrome on Windows", "usr-1");
    }

    @Test
    void seal_theSameMessageTwice_producesDifferentCiphertext() {
        NotificationMessage message = groupEvent();

        // A fresh IV each time, so two notifications of the same thing are not recognisable as such
        // from the queue - and GCM is catastrophically broken by a reused one.
        assertThat(wire.seal(message).data()).isNotEqualTo(wire.seal(message).data());
    }

    // --- round trips ---

    @Test
    void open_aSealedGroupEvent_returnsWhatWentIn() {
        NotificationMessage message = groupEvent();

        assertThat(wire.open(wire.seal(message))).isEqualTo(message);
    }

    @Test
    void open_aSealedAccountNotice_returnsTheCredentialInTheClear() {
        AccountNotificationMessage notice = AccountNotificationMessage.of(
                NotificationEvent.VERIFICATION_CODE_SENT, "usr-1",
                NotificationContext.builder().build(), "482915");

        // One lock per hop: inside the envelope the code is an ordinary string, which is what lets
        // a sender stop knowing which events carry one.
        assertThat(wire.open(wire.seal(notice))).isEqualTo(notice);
    }

    @Test
    void open_aNoticeWithNoCredential_keepsItAbsent() {
        AccountNotificationMessage notice = AccountNotificationMessage.of(
                NotificationEvent.PASSWORD_CHANGED, "usr-1",
                NotificationContext.builder().build(), null);

        assertThat(((AccountNotificationMessage) wire.open(wire.seal(notice))).secret()).isNull();
    }

    @Test
    void open_aContextCarryingADate_survivesTheRoundTrip() {
        // Why the mapper is pinned: jackson-datatype-jsr310 is not on the classpath, so the wrong
        // one writes a date and then cannot read it back, once it is already on a queue.
        NotificationMessage message = NotificationMessage.of(NotificationEvent.TASK_DUE_SOON,
                NotificationContext.builder().groupUid("grp-1").taskUid("tsk-1")
                        .dueDate(LocalDate.of(2026, 3, 1))
                        .dueTime(LocalTime.of(18, 30))
                        .dueZone("Europe/Ljubljana")
                        .recurrenceType(RecurrenceType.WEEKLY)
                        .stakeMemberUids(Set.of("gm-1")).build());

        assertThat(wire.open(wire.seal(message))).isEqualTo(message);
    }

    @Test
    void open_theEventDecidesTheShape_notAnythingOnTheWire() {
        // The one thing that genuinely changed: with the same envelope on every queue, the type
        // header always names SealedMessage, so the shape has to come from the event's class.
        assertThat(wire.open(wire.seal(groupEvent()))).isInstanceOf(NotificationMessage.class);
        assertThat(wire.open(wire.seal(AccountNotificationMessage.of(
                NotificationEvent.PASSWORD_CHANGED, "usr-1",
                NotificationContext.builder().build(), null))))
                .isInstanceOf(AccountNotificationMessage.class);
    }

    // --- hop 2 ---

    @Test
    void seal_aResolvedChannelMessage_hidesTheAddressItResolvedTo() {
        SealedMessage sealed = wire.seal(ChannelMessage.of(groupEvent(),
                new NotificationRecipient("usr-1", "gm-1", "person@example.com", AppLocale.SL, ZONE), groupEvent().context()));

        assertThat(sealed.event()).isEqualTo(NotificationEvent.TASK_ASSIGNED);
        assertThat(sealed.data()).doesNotContain("person@example.com", "gm-1");
    }

    @Test
    void seal_aResolvedAccountEmail_hidesTheAddressAndTheCredentialTogether() {
        SealedMessage sealed = wire.seal(new AccountEmailMessage("ntf-1",
                NotificationEvent.PASSWORD_RESET_LINK,
                new NotificationRecipient("usr-1", null, "person@example.com", AppLocale.EN, ZONE),
                NotificationContext.builder().build(), "the-raw-reset-token"));

        // The pairing is the exposure: an address next to the credential meant for it.
        assertThat(sealed.data()).doesNotContain("person@example.com", "the-raw-reset-token");
    }

    @Test
    void seal_aResolvedPush_hidesTheAddressItWouldBeSentTo() {
        SealedMessage sealed = wire.seal(PushMessage.of(ChannelMessage.of(groupEvent(),
                        new NotificationRecipient("usr-1", "gm-1", "person@example.com",
                                AppLocale.SL, ZONE), groupEvent().context()),
                new WebPushSubscription("sub-1", "https://push.example.com/abc123",
                        "the-p256dh-key", "the-auth-secret"), SETTINGS_URL));

        assertThat(sealed.event()).isEqualTo(NotificationEvent.TASK_ASSIGNED);
        assertThat(sealed.data())
                .doesNotContain("push.example.com", "the-p256dh-key", "the-auth-secret");
    }

    @Test
    void seal_aPush_carriesNoEmailAddressAtAll() {
        // The point of PushRecipient: an address cannot reach the push queue by mistake, because
        // there is no field for one. Asserted on the resolved shape, not the ciphertext.
        PushMessage message = PushMessage.of(ChannelMessage.of(groupEvent(),
                        new NotificationRecipient("usr-1", "gm-1", "person@example.com",
                                AppLocale.SL, ZONE), groupEvent().context()),
                new WebPushSubscription("sub-1", "https://push.example.com/abc", "p256dh", "auth"),
                SETTINGS_URL);

        assertThat(message.recipient())
                .isEqualTo(new PushRecipient("usr-1", "gm-1", AppLocale.SL, ZONE));
    }

    @Test
    void sendId_oneNotificationToSeveralDevices_namesEachSendApart() {
        ChannelMessage resolved = ChannelMessage.of(groupEvent(),
                new NotificationRecipient("usr-1", "gm-1", "person@example.com", AppLocale.EN, ZONE), groupEvent().context());

        String phone = PushMessage.of(resolved,
                new WebPushSubscription("sub-1", "https://push/1", "k", "a"), SETTINGS_URL).sendId();
        String laptop = PushMessage.of(resolved,
                new WebPushSubscription("sub-2", "https://push/2", "k", "a"), SETTINGS_URL).sendId();

        assertThat(phone).isNotEqualTo(laptop).startsWith(resolved.id() + ":");
        assertThat(laptop).startsWith(resolved.id() + ":");
    }

    // --- failure ---

    @Test
    void open_sealedUnderAnotherKey_failsWithoutEchoingThePayload() {
        SealedMessage sealed = new NotificationWire(new SecretCipher(OTHER_KEY, "OTHER_KEY"))
                .seal(groupEvent());

        // Named, because that is what id and event are kept outside the envelope for: a wrong key
        // must not leave a dead-letter queue full of messages nobody can categorise.
        assertThatThrownBy(() -> wire.open(sealed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(sealed.id())
                .hasMessageContaining("TASK_ASSIGNED")
                .hasMessageNotContaining(sealed.data());
    }

    @Test
    void open_dataThatIsNotCiphertextAtAll_failsTheSameWay() {
        assertThatThrownBy(() -> wire.open(new SealedMessage(
                "ntf-1", NotificationEvent.TASK_ASSIGNED, "not-even-base64-ciphertext")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ntf-1");
    }

    private NotificationMessage groupEvent() {
        return NotificationMessage.of(NotificationEvent.TASK_ASSIGNED,
                NotificationContext.builder()
                        .groupUid("grp-1").groupName("Apartment 4B")
                        .actorMemberUid("gm-1").actorName("Alice")
                        .taskUid("tsk-1").taskName("Take the bins out")
                        .targetMemberUid("gm-2").targetName("Bob")
                        .build());
    }
}
