package com.tasklean.api.domain.device;

import com.tasklean.api.common.web.RequestContext;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Marks the caller's device as currently in use, off a request a client makes on a timer. Its own
 * component because the throttle is the whole job: presence has to be cheap enough to record on
 * every poll, and recording it is a write.
 */
@Component
@RequiredArgsConstructor
public class DevicePresence {

    private final DeviceRepository deviceRepository;
    private final DeviceService deviceService;
    private final RequestContext requestContext;
    private final Clock clock;

    /**
     * How stale the last-used stamp must be before a poll writes it again. Presence only answers
     * whether somebody has the app open, which this granularity settles; unthrottled, the badge
     * poll would be the busiest write in the application.
     */
    @Value("${devices.presence-window:PT2M}")
    private Duration presenceWindow;

    /**
     * Records that the caller's device is in use, unless it was recorded recently.
     *
     * @param userId the caller's user id
     */
    public void seen(Long userId) {
        String clientDeviceId = requestContext.deviceId();
        if (clientDeviceId == null) {
            return;
        }

        Optional<Device> device =
                deviceRepository.findByUserIdUserAndClientDeviceIdAndIsActiveTrue(
                        userId, clientDeviceId);
        if (device.isEmpty() || !isStale(device.get().getLastUsed())) {
            return;
        }

        // Through the one writer of device activity, so the timestamp and the address cannot
        // drift apart.
        deviceService.recordActivity(device.get());
    }

    private boolean isStale(LocalDateTime lastUsed) {
        return lastUsed == null
                || lastUsed.isBefore(LocalDateTime.now(clock).minus(presenceWindow));
    }
}
