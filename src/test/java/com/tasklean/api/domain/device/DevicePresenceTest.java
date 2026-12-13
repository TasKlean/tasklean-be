package com.tasklean.api.domain.device;

import com.tasklean.api.common.web.RequestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The throttle is the whole job: presence is recorded off a call a client makes on a timer, so
 * writing on every one of them would make it the busiest write in the application.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DevicePresenceTest {

    private static final Long USER_ID = 7L;

    @Mock
    private DeviceRepository deviceRepository;
    @Mock
    private DeviceService deviceService;
    @Mock
    private RequestContext requestContext;
    @Spy
    private Clock clock = Clock.systemUTC();

    private DevicePresence devicePresence;

    @BeforeEach
    void setUp() {
        devicePresence = new DevicePresence(deviceRepository, deviceService, requestContext, clock);
        ReflectionTestUtils.setField(devicePresence, "presenceWindow", Duration.ofMinutes(2));
    }

    private static Device device(LocalDateTime lastUsed) {
        return Device.builder().idDevice(1L).uid("dev-1").clientDeviceId("client-1")
                .lastUsed(lastUsed).isActive(true).build();
    }

    @Test
    void seen_lastRecordedLongAgo_recordsActivity() {
        Device device = device(LocalDateTime.now(clock).minusMinutes(10));
        when(requestContext.deviceId()).thenReturn("client-1");
        when(deviceRepository.findByUserIdUserAndClientDeviceIdAndIsActiveTrue(USER_ID, "client-1"))
                .thenReturn(Optional.of(device));

        devicePresence.seen(USER_ID);

        // Through the one writer of device activity, so the timestamp and the address cannot
        // drift apart.
        verify(deviceService).recordActivity(device);
    }

    @Test
    void seen_recordedWithinTheWindow_writesNothing() {
        Device device = device(LocalDateTime.now(clock).minusSeconds(30));
        when(requestContext.deviceId()).thenReturn("client-1");
        when(deviceRepository.findByUserIdUserAndClientDeviceIdAndIsActiveTrue(USER_ID, "client-1"))
                .thenReturn(Optional.of(device));

        devicePresence.seen(USER_ID);

        // A poll every few seconds must not be a write every few seconds.
        verify(deviceService, never()).recordActivity(any());
    }

    @Test
    void seen_neverRecorded_recordsActivity() {
        Device device = device(null);
        when(requestContext.deviceId()).thenReturn("client-1");
        when(deviceRepository.findByUserIdUserAndClientDeviceIdAndIsActiveTrue(USER_ID, "client-1"))
                .thenReturn(Optional.of(device));

        devicePresence.seen(USER_ID);

        verify(deviceService).recordActivity(device);
    }

    @Test
    void seen_noDeviceHeader_writesNothing() {
        when(requestContext.deviceId()).thenReturn(null);

        devicePresence.seen(USER_ID);

        // Nothing to be present: a caller that names no device cannot have one looking at the app.
        verify(deviceRepository, never())
                .findByUserIdUserAndClientDeviceIdAndIsActiveTrue(any(), any());
        verify(deviceService, never()).recordActivity(any());
    }

    @Test
    void seen_deviceBelongsToSomebodyElse_writesNothing() {
        when(requestContext.deviceId()).thenReturn("client-1");
        when(deviceRepository.findByUserIdUserAndClientDeviceIdAndIsActiveTrue(USER_ID, "client-1"))
                .thenReturn(Optional.empty());

        devicePresence.seen(USER_ID);

        // The lookup is scoped to the caller, so a client id somebody else registered resolves
        // to nothing rather than to their row.
        verify(deviceService, never()).recordActivity(any());
    }

    @Test
    void seen_deviceRemovedByItsOwner_writesNothing() {
        when(requestContext.deviceId()).thenReturn("client-1");
        // A removed device keeps a valid access token until it expires, so without the is_active
        // filter the poll would keep writing a timestamp and address onto a row its owner removed.
        when(deviceRepository.findByUserIdUserAndClientDeviceIdAndIsActiveTrue(USER_ID, "client-1"))
                .thenReturn(Optional.empty());

        devicePresence.seen(USER_ID);

        verify(deviceService, never()).recordActivity(any());
    }
}
