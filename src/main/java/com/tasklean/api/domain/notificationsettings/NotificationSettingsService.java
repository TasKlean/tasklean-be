package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.catalog.NotificationEntityType;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notificationsettings.dto.*;
import com.tasklean.api.domain.usersettings.UserSettings;
import com.tasklean.api.domain.usersettings.UserSettingsRepository;
import com.tasklean.api.domain.usersettings.UserSettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The caller's own notification configuration: which channels carry which events, when to stay
 * quiet, and how often to deliver.
 *
 * <p>Only deliberate overrides are stored, so an account that has never opened the screen stores
 * no document at all and reads exactly as the catalog declares. A write replaces the whole
 * configuration, which is what a PUT means everywhere else in this API.
 */
@Service
@RequiredArgsConstructor
public class NotificationSettingsService {

    // The row belongs to UserSettingsService, which is the one place it is found-or-created; the
    // repository is injected only for the read, which creates nothing.
    private final UserSettingsService userSettingsService;
    private final UserSettingsRepository userSettingsRepository;
    private final NotificationSettingsResolver resolver;

    /**
     * The caller's configuration, with every configurable event resolved. Events a user has never
     * touched come back at their catalog default, so a client needs no knowledge of the defaults.
     *
     * @param userId the authenticated caller's internal id
     * @return the whole screen in one object
     */
    @Transactional(readOnly = true)
    public NotificationSettingsResponse getMySettings(Long userId) {
        return userSettingsRepository.findByUserIdUser(userId)
                .map(this::effective)
                .orElseGet(() -> effective(new UserSettings()));
    }

    /**
     * Replaces the caller's configuration. Any override the request leaves out is removed, so the
     * request states the complete desired state rather than a patch.
     *
     * @param userId  the authenticated caller's internal id
     * @param request the complete configuration
     * @return the configuration as it now resolves
     * @throws InvalidRequestException   if quiet hours are half-set or start where they end, or a
     *                                   named event or subject is not configurable
     * @throws ResourceNotFoundException if the user no longer exists
     */
    public NotificationSettingsResponse replaceMySettings(Long userId,
                                                          NotificationSettingsRequest request) {
        validate(request);
        return userSettingsService.write(userId, settings -> {
            settings.setNotifications(documentFrom(request));
            settings.setQuietHoursStart(request.getQuietHoursStart());
            settings.setQuietHoursEnd(request.getQuietHoursEnd());
            return effective(settings);
        });
    }

    // Validated before the transaction opens: nothing here needs stored state, and a refused
    // request should not have taken a write lock to find out.
    private void validate(NotificationSettingsRequest request) {
        if ((request.getQuietHoursStart() == null) != (request.getQuietHoursEnd() == null)) {
            throw new InvalidRequestException("Quiet hours need both a start and an end",
                    ErrorCodes.NOTIFICATION_QUIET_HOURS_INCOMPLETE);
        }
        // A start equal to its end describes no stretch of time at all, and the two readings of it
        // - silence nothing, or silence the whole day - are too far apart to pick on somebody's
        // behalf. Its own code: one code must never carry two messages.
        if (request.getQuietHoursStart() != null
                && request.getQuietHoursStart().equals(request.getQuietHoursEnd())) {
            throw new InvalidRequestException("Quiet hours cannot start and end at the same time",
                    ErrorCodes.NOTIFICATION_QUIET_HOURS_EMPTY);
        }
        if (request.getEvents() != null) {
            for (EventOverride override : request.getEvents()) {
                if (!override.event().isConfigurable()) {
                    throw new InvalidRequestException(
                            "Account notices cannot be configured: " + override.event(),
                            ErrorCodes.NOTIFICATION_EVENT_NOT_CONFIGURABLE);
                }
            }
        }
        if (request.getEntities() != null) {
            for (EntityOverride override : request.getEntities()) {
                if (!configurableEntities().contains(override.entity())) {
                    throw new InvalidRequestException(
                            "Account notices cannot be configured: " + override.entity(),
                            ErrorCodes.NOTIFICATION_EVENT_NOT_CONFIGURABLE);
                }
            }
        }
    }

    // A document with nothing in it is stored as nothing, so "never configured" and "configured
    // back to the defaults" are the same state rather than two that read alike.
    private NotificationOverrides documentFrom(NotificationSettingsRequest request) {
        NotificationOverrides document = new NotificationOverrides(
                request.getChannels(),
                keyed(request.getEntities(), o -> o.entity().name(), EntityOverride::email, EntityOverride::push),
                keyed(request.getEvents(), o -> o.event().name(), EventOverride::email, EventOverride::push));
        return document.isEmpty() ? null : document;
    }

    // A null flag is not an override, so an entry saying nothing is left out entirely: that is
    // what keeps the document sparse and the catalog the single source of a default.
    private <T> Map<String, ChannelOverride> keyed(List<T> overrides,
                                                   Function<T, String> key,
                                                   Function<T, Boolean> email,
                                                   Function<T, Boolean> push) {
        if (overrides == null || overrides.isEmpty()) {
            return null;
        }
        Map<String, ChannelOverride> keyed = new LinkedHashMap<>();
        for (T override : overrides) {
            ChannelOverride flags = new ChannelOverride(email.apply(override), push.apply(override));
            if (!flags.isEmpty()) {
                keyed.put(key.apply(override), flags);
            }
        }
        return keyed.isEmpty() ? null : keyed;
    }

    private NotificationSettingsResponse effective(UserSettings settings) {
        NotificationOverrides overrides = settings.getNotifications();
        return new NotificationSettingsResponse(
                settings.getQuietHoursStart(),
                settings.getQuietHoursEnd(),
                settings.getEmailCadence() == null
                        ? UserSettings.DEFAULT_CADENCE : settings.getEmailCadence(),
                settings.getPushCadence() == null
                        ? UserSettings.DEFAULT_CADENCE : settings.getPushCadence(),
                overrides == null ? ChannelOverride.none() : overrides.forChannel(),
                entityOverrides(overrides),
                resolvedEvents(overrides));
    }

    // The overrides are reported as saved rather than resolved: a parent switch with nothing said
    // about it is genuinely unset, which is what lets a client render it as neither on nor off.
    private List<EntityOverride> entityOverrides(NotificationOverrides overrides) {
        return configurableEntities().stream()
                .map(entity -> {
                    ChannelOverride saved = overrides == null
                            ? null : overrides.forEntity(entity.name());
                    return new EntityOverride(entity,
                            saved == null ? null : saved.email(),
                            saved == null ? null : saved.push());
                })
                .toList();
    }

    // No mutes here: a mute belongs to one membership, so it is the member settings screen that
    // reports it. This is the account-wide answer.
    private List<EventSetting> resolvedEvents(NotificationOverrides overrides) {
        return Arrays.stream(NotificationEvent.values())
                .filter(NotificationEvent::isConfigurable)
                .map(event -> new EventSetting(event, event.getEntity(),
                        resolver.isEnabled(event, NotificationChannel.EMAIL, overrides, Set.of()),
                        resolver.isEnabled(event, NotificationChannel.PUSH, overrides, Set.of())))
                .toList();
    }

    // Derived from the catalog rather than listed, so an entity that stops carrying configurable
    // events stops appearing on the screen without anybody editing a list.
    private Set<NotificationEntityType> configurableEntities() {
        Set<NotificationEntityType> entities = new LinkedHashSet<>();
        for (NotificationEvent event : NotificationEvent.values()) {
            if (event.isConfigurable()) {
                entities.add(event.getEntity());
            }
        }
        return entities;
    }
}
