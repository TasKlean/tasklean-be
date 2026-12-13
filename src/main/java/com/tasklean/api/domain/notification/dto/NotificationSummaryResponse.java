package com.tasklean.api.domain.notification.dto;

import java.time.LocalDateTime;

/**
 * The badge, in one call. Sized to be polled: a count and a timestamp, so a client can tell
 * "nothing new" from "refetch the list" without reading a single notification.
 *
 * @param unread      how many unread notifications the caller has
 * @param newestAt    when the caller's newest notification was raised, or null if they have none
 * @param settingsUrl where the caller goes to change what they receive
 */
public record NotificationSummaryResponse(long unread, LocalDateTime newestAt, String settingsUrl) {
}
