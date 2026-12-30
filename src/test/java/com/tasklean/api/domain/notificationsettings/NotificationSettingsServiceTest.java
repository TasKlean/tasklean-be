package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.domain.notification.catalog.NotificationEntityType;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notificationsettings.dto.*;
import com.tasklean.api.domain.usersettings.UserSettings;
import com.tasklean.api.domain.usersettings.UserSettingsRepository;
import com.tasklean.api.domain.usersettings.UserSettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** The account-wide settings rules: full-replace semantics, sparseness, and what is refusable. */
@ExtendWith(MockitoExtension.class)
class NotificationSettingsServiceTest {

    @Mock
    private UserSettingsService userSettingsService;

    @Mock
    private UserSettingsRepository userSettingsRepository;

    @Spy
    private NotificationSettingsResolver resolver = new NotificationSettingsResolver();

    @InjectMocks
    private NotificationSettingsService service;

    private static final Long USER_ID = 1L;

    // An account that has never saved anything: no row at all, so no document either.
    private void givenNoRow() {
        when(userSettingsRepository.findByUserIdUser(USER_ID)).thenReturn(Optional.empty());
    }

    // The write runs the caller's mutation against this row, so a test can read what it set.
    private void givenTheWriteAppliesTo(UserSettings row) {
        when(userSettingsService.write(eq(USER_ID), any())).thenAnswer(invocation -> {
            Function<UserSettings, Object> mutation = invocation.getArgument(1);
            return mutation.apply(row);
        });
    }

    private NotificationSettingsRequest request() {
        return new NotificationSettingsRequest();
    }

    // --- what the read publishes ---

    @Test
    void getMySettings_noDocument_resolvesEveryConfigurableEventToItsCatalogDefault() {
        givenNoRow();
        NotificationSettingsResponse response = service.getMySettings(USER_ID);

        assertThat(response.events())
                .as("every configurable event is listed, so a client never needs the defaults")
                .hasSize(25);
        assertThat(response.events())
                .filteredOn(entry -> entry.event() == NotificationEvent.TASK_ASSIGNED)
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.push()).isTrue();
                    assertThat(entry.email()).isFalse();
                });
    }

    @Test
    void getMySettings_noDocument_reportsParentSwitchesAsUnset() {
        givenNoRow();
        NotificationSettingsResponse response = service.getMySettings(USER_ID);

        assertThat(response.channels().email()).isNull();
        assertThat(response.channels().push()).isNull();
        assertThat(response.entities())
                .as("one entry per configurable subject, each genuinely unset")
                .hasSize(4)
                .allSatisfy(entry -> {
                    assertThat(entry.email()).isNull();
                    assertThat(entry.push()).isNull();
                });
    }

    @Test
    void getMySettings_noRow_readsAsTheDefaults() {
        givenNoRow();
        NotificationSettingsResponse response = service.getMySettings(USER_ID);

        assertThat(response.quietHoursStart()).isNull();
        assertThat(response.emailCadence()).isEqualTo(NotificationCadence.IMMEDIATE);
        assertThat(response.pushCadence()).isEqualTo(NotificationCadence.IMMEDIATE);
    }

    @Test
    void getMySettings_accountNotices_areAbsentFromTheScreen() {
        givenNoRow();
        NotificationSettingsResponse response = service.getMySettings(USER_ID);

        assertThat(response.events())
                .as("a security notice is not a setting, so offering it would be a lie")
                .noneMatch(entry -> entry.event() == NotificationEvent.PASSWORD_CHANGED);
        assertThat(response.entities())
                .noneMatch(entry -> entry.entity() == NotificationEntityType.ACCOUNT);
    }

    // --- what the write stores ---

    @Test
    void replaceMySettings_nullFlag_isNotStoredAsAChoice() {
        UserSettings row = new UserSettings();
        givenTheWriteAppliesTo(row);
        NotificationSettingsRequest request = request();
        request.setChannels(new ChannelOverride(false, null));

        service.replaceMySettings(USER_ID, request);

        assertThat(row.getNotifications().channels().email()).isFalse();
        assertThat(row.getNotifications().channels().push())
                .as("a null flag is not a choice, which is what keeps the document sparse")
                .isNull();
    }

    @Test
    void replaceMySettings_eventOverride_isKeyedByTheEventName() {
        UserSettings row = new UserSettings();
        givenTheWriteAppliesTo(row);
        NotificationSettingsRequest request = request();
        request.setEvents(List.of(new EventOverride(NotificationEvent.TASK_ASSIGNED, true, false)));

        service.replaceMySettings(USER_ID, request);

        assertThat(row.getNotifications().events())
                .as("names rather than enum keys, so the catalog can change without a migration")
                .containsOnlyKeys("TASK_ASSIGNED");
        assertThat(row.getNotifications().forEvent("TASK_ASSIGNED"))
                .isEqualTo(new ChannelOverride(true, false));
        assertThat(row.getNotifications().entities()).isNull();
    }

    @Test
    void replaceMySettings_removesWhatTheRequestLeavesOut() {
        UserSettings row = UserSettings.builder()
                .notifications(new NotificationOverrides(new ChannelOverride(null, false),
                        null, null))
                .build();
        givenTheWriteAppliesTo(row);

        service.replaceMySettings(USER_ID, request());

        assertThat(row.getNotifications())
                .as("a PUT carries the whole state, so an omitted override is cleared")
                .isNull();
    }

    @Test
    void replaceMySettings_nothingChosenAnywhere_storesNoDocumentAtAll() {
        UserSettings row = new UserSettings();
        givenTheWriteAppliesTo(row);
        NotificationSettingsRequest request = request();
        request.setChannels(ChannelOverride.none());
        request.setEvents(List.of(new EventOverride(NotificationEvent.TASK_ASSIGNED, null, null)));

        service.replaceMySettings(USER_ID, request);

        assertThat(row.getNotifications())
                .as("never configured and configured back to the defaults are the same state")
                .isNull();
    }

    @Test
    void replaceMySettings_quietHours_areSavedOnTheRow() {
        UserSettings row = new UserSettings();
        givenTheWriteAppliesTo(row);
        NotificationSettingsRequest request = request();
        request.setQuietHoursStart(LocalTime.of(22, 0));
        request.setQuietHoursEnd(LocalTime.of(7, 0));

        service.replaceMySettings(USER_ID, request);

        assertThat(row.getQuietHoursStart()).isEqualTo(LocalTime.of(22, 0));
        assertThat(row.getQuietHoursEnd()).isEqualTo(LocalTime.of(7, 0));
    }

    // --- what the write refuses ---

    @Test
    void replaceMySettings_quietHoursWithNoEnd_throwsBeforeAnyWrite() {
        NotificationSettingsRequest request = request();
        request.setQuietHoursStart(LocalTime.of(22, 0));

        assertThatThrownBy(() -> service.replaceMySettings(USER_ID, request))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("both a start and an end");

        verify(userSettingsService, never()).write(any(), any());
    }

    @Test
    void replaceMySettings_quietHoursStartingWhereTheyEnd_throwsBeforeAnyWrite() {
        NotificationSettingsRequest request = request();
        request.setQuietHoursStart(LocalTime.of(22, 0));
        request.setQuietHoursEnd(LocalTime.of(22, 0));

        // No stretch of time at all, and its two readings - silence nothing, or silence the whole
        // day - are too far apart to pick on somebody's behalf.
        assertThatThrownBy(() -> service.replaceMySettings(USER_ID, request))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("start and end at the same time");

        verify(userSettingsService, never()).write(any(), any());
    }

    @Test
    void replaceMySettings_accountNoticeNamedAsAnEvent_throws() {
        NotificationSettingsRequest request = request();
        request.setEvents(List.of(new EventOverride(NotificationEvent.PASSWORD_CHANGED, true, null)));

        assertThatThrownBy(() -> service.replaceMySettings(USER_ID, request))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("cannot be configured");
    }

    @Test
    void replaceMySettings_accountSubjectNamedAsAnEntity_throws() {
        NotificationSettingsRequest request = request();
        request.setEntities(List.of(
                new EntityOverride(NotificationEntityType.ACCOUNT, false, null)));

        assertThatThrownBy(() -> service.replaceMySettings(USER_ID, request))
                .isInstanceOf(InvalidRequestException.class)
                .hasFieldOrPropertyWithValue("code", ErrorCodes.NOTIFICATION_EVENT_NOT_CONFIGURABLE);
    }
}
