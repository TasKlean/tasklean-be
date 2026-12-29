package com.tasklean.api.domain.usersettings;

import com.tasklean.api.common.BaseEntity;
import com.tasklean.api.common.validation.FieldLimits;
import com.tasklean.api.domain.notificationsettings.NotificationCadence;
import com.tasklean.api.domain.notificationsettings.NotificationOverrides;
import com.tasklean.api.domain.user.User;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalTime;

@Entity
@Table(name = "user_settings")
// One row, several sections, two writers - the appearance endpoint and the notifications
// endpoint. Without this Hibernate writes every column, so either would revert the other.
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserSettings extends BaseEntity {

    // The settings a user has until they save their own; also the column DEFAULTs in the migration.
    public static final Theme DEFAULT_THEME = Theme.SYSTEM;
    public static final AppLocale DEFAULT_LOCALE = AppLocale.EN;
    public static final NotificationCadence DEFAULT_CADENCE = NotificationCadence.IMMEDIATE;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id_user_settings")
    private Long idUserSettings;

    // One row per user: @ManyToOne with a unique join column, keeping the codebase's
    // @ManyToOne-only relationship style while the DB constraint enforces the 1:1.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "theme", nullable = false, length = 20)
    private Theme theme = DEFAULT_THEME;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "locale", nullable = false, length = 10)
    private AppLocale locale = DEFAULT_LOCALE;

    // Every deliberate notification choice the account has made, and nothing else: an absent key
    // reads as the catalog's default, so a user who has never opened the screen stores no document.
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "notifications", columnDefinition = "jsonb")
    private NotificationOverrides notifications;

    // The clock this person reads everything in. Null means not recorded yet, which a notification
    // answers with the group's zone, and an account notice - having no group - with UTC.
    @Column(name = "time_zone", length = FieldLimits.TIME_ZONE)
    private String timeZone;

    // True pins that zone, false follows whichever device they are on. Stored for the client like
    // theme; nothing on the server branches on it.
    @Builder.Default
    @Column(name = "tz_device_fixed", nullable = false)
    private Boolean tzDeviceFixed = false;

    // Both ends move together, enforced by a CHECK: half a window silences an arbitrary stretch.
    @Column(name = "quiet_hours_start")
    private LocalTime quietHoursStart;

    @Column(name = "quiet_hours_end")
    private LocalTime quietHoursEnd;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "email_cadence", nullable = false, length = 20)
    private NotificationCadence emailCadence = DEFAULT_CADENCE;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "push_cadence", nullable = false, length = 20)
    private NotificationCadence pushCadence = DEFAULT_CADENCE;
}
