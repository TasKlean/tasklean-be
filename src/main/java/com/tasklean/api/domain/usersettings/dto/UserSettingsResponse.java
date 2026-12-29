package com.tasklean.api.domain.usersettings.dto;

import com.tasklean.api.domain.usersettings.AppLocale;
import com.tasklean.api.domain.usersettings.Theme;
import com.tasklean.api.domain.usersettings.UserSettings;

/**
 * The caller's UI settings.
 *
 * @param theme         the colour-scheme preference
 * @param locale        the UI language (lowercase the name for the BCP-47 tag)
 * @param timeZone      the clock this person reads timestamps in, as an IANA name, or null where
 *                      none has been recorded - a notification then falls back to the group's zone
 * @param tzDeviceFixed whether that zone was chosen (true) or follows whichever device they are on
 *                      (false). For the client alone: nothing on the server branches on it
 */
public record UserSettingsResponse(Theme theme, AppLocale locale, String timeZone,
                                   Boolean tzDeviceFixed) {

    public static UserSettingsResponse from(UserSettings settings) {
        return new UserSettingsResponse(settings.getTheme(), settings.getLocale(),
                settings.getTimeZone(), settings.getTzDeviceFixed());
    }

    /** What a user gets back before they have ever saved settings (nothing is persisted). */
    public static UserSettingsResponse defaults() {
        return new UserSettingsResponse(UserSettings.DEFAULT_THEME, UserSettings.DEFAULT_LOCALE,
                null, false);
    }
}
