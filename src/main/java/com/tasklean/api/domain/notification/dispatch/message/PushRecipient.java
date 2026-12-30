package com.tasklean.api.domain.notification.dispatch.message;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.usersettings.AppLocale;

/**
 * Who a push is for, as a push sender needs them. Deliberately not {@link NotificationRecipient}:
 * that one carries an email address, which a push has no use for, so a separate shape is what makes
 * an address physically unable to reach the push queue rather than something to remember.
 *
 * @param userUid   the account, for the sender's own log lines
 * @param memberUid the membership the notification is about, so a settings link can point at the
 *                  right household
 * @param locale    the language to render in
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PushRecipient(String userUid, String memberUid, AppLocale locale,
                            String timeZone) {
}
