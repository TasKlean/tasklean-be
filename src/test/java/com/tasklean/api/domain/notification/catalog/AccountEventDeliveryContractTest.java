package com.tasklean.api.domain.notification.catalog;

import com.tasklean.api.common.email.Delivery;
import com.tasklean.api.common.email.EmailContent;
import com.tasklean.api.common.email.EmailTemplates;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The register pairing every {@code ACCOUNT} event's {@code failsRequest} flag with the delivery
 * policy of the email it sends. The two are the same judgement — may this flow answer an error when
 * the message cannot be handed over? — written down twice, and they must not disagree.
 *
 * <p>Written while {@link Delivery} still exists: the cutover deletes it and leaves the flag as the
 * only statement of the policy, so this is what proves the flag inherited the right values rather
 * than new ones somebody guessed.
 */
class AccountEventDeliveryContractTest {

    private static final EmailTemplates TEMPLATES = new EmailTemplates("https://app.test");

    /** One account email: which template method sends it, and how to compose it. */
    private record AccountMail(String method, Supplier<EmailContent> compose) {
    }

    // Add a row when an ACCOUNT event is added, or when a template is. Both directions are
    // asserted below, so neither can be left out quietly.
    private static final Map<NotificationEvent, AccountMail> REGISTER = register();

    private static Map<NotificationEvent, AccountMail> register() {
        Map<NotificationEvent, AccountMail> mails = new EnumMap<>(NotificationEvent.class);
        // The one template whose policy its caller chooses, so these two rows state what the call
        // site passes rather than reading it off the template. They are the whole reason one
        // template needs two events: registration cannot succeed without the code, and a resend
        // must stay indistinguishable from the no-op it performs for an address that does not exist.
        mails.put(NotificationEvent.VERIFICATION_CODE_SENT, new AccountMail("verificationCode",
                () -> TEMPLATES.verificationCode("to@tasklean.app", "123456", Delivery.ESSENTIAL)));
        mails.put(NotificationEvent.VERIFICATION_CODE_RESENT, new AccountMail("verificationCode",
                () -> TEMPLATES.verificationCode("to@tasklean.app", "123456", Delivery.ADVISORY)));

        mails.put(NotificationEvent.WELCOME,
                new AccountMail("welcome", TEMPLATES::welcome));
        mails.put(NotificationEvent.REGISTRATION_ON_EXISTING_EMAIL,
                new AccountMail("registrationAttempt", TEMPLATES::registrationAttempt));
        mails.put(NotificationEvent.PASSWORD_RESET_LINK,
                new AccountMail("passwordReset", () -> TEMPLATES.passwordReset("tok")));
        mails.put(NotificationEvent.PASSWORD_RESET_ON_GOOGLE_ACCOUNT,
                new AccountMail("googleOnlyReset", TEMPLATES::googleOnlyReset));
        mails.put(NotificationEvent.PASSWORD_CHANGED,
                new AccountMail("passwordChanged", TEMPLATES::passwordChanged));
        mails.put(NotificationEvent.PASSWORD_SET,
                new AccountMail("passwordSet", TEMPLATES::passwordSet));
        mails.put(NotificationEvent.GOOGLE_LINKED,
                new AccountMail("googleLinked", TEMPLATES::googleLinked));
        mails.put(NotificationEvent.GOOGLE_UNLINKED,
                new AccountMail("googleUnlinked", TEMPLATES::googleUnlinked));
        mails.put(NotificationEvent.ACCOUNT_DEACTIVATED,
                new AccountMail("accountDeactivated", TEMPLATES::accountDeactivated));
        mails.put(NotificationEvent.TWO_FACTOR_ENABLED,
                new AccountMail("twoFactorEnabled", TEMPLATES::twoFactorEnabled));
        mails.put(NotificationEvent.TWO_FACTOR_DISABLED,
                new AccountMail("twoFactorDisabled", TEMPLATES::twoFactorDisabled));
        mails.put(NotificationEvent.RECOVERY_CODES_REGENERATED,
                new AccountMail("recoveryCodesRegenerated", TEMPLATES::recoveryCodesRegenerated));
        mails.put(NotificationEvent.RECOVERY_CODE_USED,
                new AccountMail("recoveryCodeUsed", TEMPLATES::recoveryCodeUsed));
        mails.put(NotificationEvent.NEW_DEVICE_SIGN_IN,
                new AccountMail("newSignIn", () -> TEMPLATES.newSignIn("Chrome", "203.0.113.7")));
        return mails;
    }

    @ParameterizedTest
    @EnumSource(NotificationEvent.class)
    void accountEvent_flagAgreesWithTheDeliveryPolicyOfItsEmail(NotificationEvent event) {
        if (event.isConfigurable()) {
            return;
        }

        AccountMail mail = REGISTER.get(event);
        assertThat(mail)
                .as("%s is an ACCOUNT event, so it must be registered against the email it sends "
                        + "and its flag held to that email's policy", event.name())
                .isNotNull();

        boolean essential = mail.compose().get().delivery() == Delivery.ESSENTIAL;
        assertThat(event.isFailsRequest())
                .as("%s sends %s, which is %s, so failsRequest must say the same. An essential "
                        + "notice on a path with a branch that sends nothing is an enumeration "
                        + "oracle: the error itself says which branch ran", event.name(),
                        mail.method(), essential ? "ESSENTIAL" : "ADVISORY")
                .isEqualTo(essential);
    }

    @Test
    void register_coversEveryTemplate() {
        Set<String> templateMethods = Arrays.stream(EmailTemplates.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()))
                .filter(method -> method.getReturnType() == EmailContent.class)
                .map(Method::getName)
                .collect(Collectors.toUnmodifiableSet());

        Set<String> registered = REGISTER.values().stream()
                .map(AccountMail::method)
                .collect(Collectors.toUnmodifiableSet());

        // The other direction: a template nothing raises would never be sent once the call sites
        // publish an event instead of calling a template.
        assertThat(registered)
                .as("every template must belong to an ACCOUNT event")
                .containsExactlyInAnyOrderElementsOf(templateMethods);
    }
}
