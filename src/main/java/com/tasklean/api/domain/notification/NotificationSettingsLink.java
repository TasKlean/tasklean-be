package com.tasklean.api.domain.notification;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Builds the link to the settings screen that every notification carries, whichever channel it
 * goes out on. One place decides where that screen is, so the in-app row, the push payload and the
 * email footer cannot drift apart.
 */
@Component
public class NotificationSettingsLink {

    private final String baseUrl;

    /**
     * @param baseUrl the frontend origin links point at; any trailing slash is stripped so a link
     *                never ends up with two
     */
    public NotificationSettingsLink(@Value("${app.base-url}") String baseUrl) {
        this.baseUrl = StringUtils.trimTrailingCharacter(baseUrl, '/');
    }

    /**
     * The settings a notification's recipient would change to stop receiving it.
     *
     * @param groupUid the group the event belongs to, or null for an account-wide notice
     * @return the absolute link to the settings screen, scoped to that group when there is one
     */
    public String forGroup(String groupUid) {
        if (groupUid == null) {
            return baseUrl + "/settings/notifications";
        }
        return baseUrl + "/settings/notifications?group="
                + URLEncoder.encode(groupUid, StandardCharsets.UTF_8);
    }
}
