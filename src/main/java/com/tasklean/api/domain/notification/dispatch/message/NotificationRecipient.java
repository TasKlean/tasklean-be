package com.tasklean.api.domain.notification.dispatch.message;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.usersettings.AppLocale;

/**
 * One person as a sender sees them: everything needed to deliver to them, and nothing that needs a
 * database to resolve.
 *
 * <p>The dispatcher is what resolves this, because an address and a language are per recipient and
 * reading either is a query. A sender that had to look them up could not live outside this process,
 * which is the whole reason the context is a snapshot.
 *
 * @param userUid   the account, for tracing and for the devices a push will go to
 * @param memberUid the membership the notification is about; null for an account notice, which
 *                  belongs to no group
 * @param email     the address to send to
 * @param locale    the language to render in
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record NotificationRecipient(String userUid, String memberUid, String email,
                                    AppLocale locale, String timeZone) {
}
