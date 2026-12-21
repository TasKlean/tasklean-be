package com.tasklean.api.domain.pushsubscription;

import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.device.Device;
import com.tasklean.api.domain.device.DeviceRepository;
import com.tasklean.api.domain.pushsubscription.dto.PushSubscriptionRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * A device's push address: stored when its owner accepts the browser prompt, deleted when they turn
 * push off. The row's existence is the switch, so there is no second flag to disagree with it.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PushSubscriptionService {

    private final PushSubscriptionRepository pushSubscriptionRepository;
    private final DeviceRepository deviceRepository;

    /**
     * Stores or replaces the push address for one of the caller's devices.
     *
     * <p>Replaces rather than adds: a browser issues one subscription per service-worker
     * registration, so a second row for the same device could only be a stale one. The device
     * lookup filters on the caller and on is_active, so a device somebody removed cannot be given a
     * push address by naming its uid.
     *
     * @param userId    the caller's user id
     * @param deviceUid the device the subscription belongs to
     * @param request   the browser's subscription
     * @throws ResourceNotFoundException if the device doesn't exist or isn't the caller's
     */
    @Transactional
    public void subscribe(Long userId, String deviceUid, PushSubscriptionRequest request) {
        Device device = ownedDevice(userId, deviceUid);

        PushSubscription subscription = pushSubscriptionRepository
                .findByDeviceIdDevice(device.getIdDevice())
                .orElseGet(() -> PushSubscription.builder()
                        .uid(UUID.randomUUID().toString())
                        .device(device)
                        .build());
        subscription.setEndpoint(request.getEndpoint());
        subscription.setP256dh(request.getKeys().getP256dh());
        subscription.setAuth(request.getKeys().getAuth());
        pushSubscriptionRepository.save(subscription);

        // Never the endpoint or either key: the endpoint alone is enough to send to a device.
        log.info("Push subscription stored: deviceUid={} subscription={}", deviceUid,
                subscription.getUid());
    }

    /**
     * Turns push off for one of the caller's devices by deleting its address.
     *
     * <p>Succeeds whether or not one was stored: the caller asked for push to be off, and it is.
     *
     * @param userId    the caller's user id
     * @param deviceUid the device to stop pushing to
     * @throws ResourceNotFoundException if the device doesn't exist or isn't the caller's
     */
    @Transactional
    public void unsubscribe(Long userId, String deviceUid) {
        Device device = ownedDevice(userId, deviceUid);

        int removed = pushSubscriptionRepository.deleteByDeviceIds(List.of(device.getIdDevice()));
        if (removed > 0) {
            log.info("Push subscription removed: deviceUid={}", deviceUid);
        }
    }

    private Device ownedDevice(Long userId, String deviceUid) {
        return deviceRepository.findByUidAndUserIdUserAndIsActiveTrue(deviceUid, userId)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.DEVICE_NOT_FOUND));
    }
}
