package com.tasklean.api.domain.pushsubscription;

import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.device.Device;
import com.tasklean.api.domain.device.DeviceRepository;
import com.tasklean.api.domain.pushsubscription.dto.PushSubscriptionRequest;
import com.tasklean.api.domain.user.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Who may store a push address, and what turning push off actually does. The row's existence is the
 * switch, so there is no flag here to get out of step with it.
 */
@ExtendWith(MockitoExtension.class)
class PushSubscriptionServiceTest {

    private static final Long USER_ID = 7L;
    private static final String DEVICE_UID = "dev-1";

    @Mock
    private PushSubscriptionRepository pushSubscriptionRepository;
    @Mock
    private DeviceRepository deviceRepository;

    @InjectMocks
    private PushSubscriptionService pushSubscriptionService;

    private static Device device() {
        return Device.builder().idDevice(1L).uid(DEVICE_UID).isActive(true)
                .user(User.builder().idUser(USER_ID).build()).build();
    }

    private static PushSubscriptionRequest request(String endpoint) {
        return new PushSubscriptionRequest(endpoint,
                new PushSubscriptionRequest.Keys("a-public-key", "an-auth-secret"));
    }

    private void callerOwnsTheDevice() {
        when(deviceRepository.findByUidAndUserIdUserAndIsActiveTrue(DEVICE_UID, USER_ID))
                .thenReturn(Optional.of(device()));
    }

    @Test
    void subscribe_firstTimeForADevice_storesTheAddressWithAUid() {
        callerOwnsTheDevice();
        when(pushSubscriptionRepository.findByDeviceIdDevice(1L)).thenReturn(Optional.empty());
        ArgumentCaptor<PushSubscription> saved = ArgumentCaptor.captor();

        pushSubscriptionService.subscribe(USER_ID, DEVICE_UID, request("https://push/abc"));

        verify(pushSubscriptionRepository).save(saved.capture());
        assertThat(saved.getValue().getUid()).isNotBlank();
        assertThat(saved.getValue().getEndpoint()).isEqualTo("https://push/abc");
    }

    @Test
    void subscribe_deviceAlreadySubscribed_replacesRatherThanAddsASecond() {
        callerOwnsTheDevice();
        PushSubscription existing = PushSubscription.builder().uid("sub-1").device(device())
                .endpoint("https://push/old").p256dh("old").auth("old").build();
        when(pushSubscriptionRepository.findByDeviceIdDevice(1L)).thenReturn(Optional.of(existing));
        ArgumentCaptor<PushSubscription> saved = ArgumentCaptor.captor();

        pushSubscriptionService.subscribe(USER_ID, DEVICE_UID, request("https://push/new"));

        // A browser issues one subscription per service-worker registration, so a second row for
        // the same device could only be a stale one - and the unique constraint would refuse it.
        verify(pushSubscriptionRepository).save(saved.capture());
        assertThat(saved.getValue().getUid()).isEqualTo("sub-1");
        assertThat(saved.getValue().getEndpoint()).isEqualTo("https://push/new");
    }

    @Test
    void subscribe_someoneElsesDevice_isNotFound() {
        when(deviceRepository.findByUidAndUserIdUserAndIsActiveTrue(DEVICE_UID, USER_ID))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() ->
                pushSubscriptionService.subscribe(USER_ID, DEVICE_UID, request("https://push/abc")))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(pushSubscriptionRepository, never()).save(any());
    }

    @Test
    void unsubscribe_noAddressStored_stillSucceeds() {
        callerOwnsTheDevice();
        when(pushSubscriptionRepository.deleteByDeviceIds(List.of(1L))).thenReturn(0);

        // The caller asked for push to be off on this device, and it is.
        pushSubscriptionService.unsubscribe(USER_ID, DEVICE_UID);

        verify(pushSubscriptionRepository).deleteByDeviceIds(List.of(1L));
    }
}
