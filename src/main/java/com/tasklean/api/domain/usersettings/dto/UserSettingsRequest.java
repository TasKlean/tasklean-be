package com.tasklean.api.domain.usersettings.dto;

import com.tasklean.api.common.validation.FieldLimits;
import com.tasklean.api.common.validation.ValidTimeZone;
import com.tasklean.api.domain.usersettings.AppLocale;
import com.tasklean.api.domain.usersettings.Theme;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.*;

/**
 * Request body for replacing the caller's settings — a full PUT, so every field is sent each time.
 * Theme and locale are required; the zone preference is optional, an account that has never
 * recorded one being answered with the group's zone instead.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserSettingsRequest {

    @NotNull(message = "Theme is required")
    private Theme theme;

    @NotNull(message = "Locale is required")
    private AppLocale locale;

    /**
     * The clock to show this person's timestamps in, as an IANA name. Optional: absent means none is
     * recorded, which a notification answers with the group's zone. Send it alongside
     * {@code tzDeviceFixed}, a PUT carrying the whole section.
     */
    @Size(max = FieldLimits.TIME_ZONE)
    @ValidTimeZone
    private String timeZone;

    /**
     * True to keep {@code timeZone} as sent; false to follow whichever device the caller is on, in
     * which case the client refreshes it. Absent means false, so an app that omits it un-pins.
     */
    private Boolean tzDeviceFixed;
}
