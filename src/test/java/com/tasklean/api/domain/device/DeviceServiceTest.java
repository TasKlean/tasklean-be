package com.tasklean.api.domain.device;

import com.tasklean.api.auth.refresh.RefreshTokenRepository;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.common.web.RequestContext;
import com.tasklean.api.domain.auditlog.AuditAction;
import com.tasklean.api.domain.auditlog.AuditLogService;
import com.tasklean.api.domain.device.dto.MyDeviceResponse;
import com.tasklean.api.domain.pushsubscription.PushSubscriptionRepository;
import com.tasklean.api.domain.user.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeviceServiceTest {

    @Mock
    private DeviceRepository deviceRepository;
    @Mock
    private RefreshTokenRepository refreshTokenRepository;
    @Mock
    private PushSubscriptionRepository pushSubscriptionRepository;
    @Mock
    private RequestContext requestContext;
    @Mock
    private AuditLogService auditLogService;
    @Spy
    private Clock clock = Clock.systemUTC();
    @InjectMocks
    private DeviceService deviceService;

    private static final Long USER_ID = 1L;

    private User user() {
        return User.builder().idUser(USER_ID).build();
    }

    private Device ownedDevice(Long id, String clientId) {
        return Device.builder().idDevice(id).uid("dev-uid-" + id).clientDeviceId(clientId)
                .deviceName("Chrome on Windows").isActive(true).user(user()).build();
    }

    private void callerOwns(Device device) {
        when(deviceRepository.findByUidAndUserIdUserAndIsActiveTrue(device.getUid(), USER_ID))
                .thenReturn(Optional.of(device));
    }

    // --- resolveLoginDevice ---

    @Test
    void resolveLoginDevice_noDeviceId_returnsEmptyOutcome() {
        when(requestContext.deviceId()).thenReturn(null);

        DeviceLoginOutcome outcome = deviceService.resolveLoginDevice(user());

        assertThat(outcome.device()).isNull();
        assertThat(outcome.isNew()).isFalse();
        verify(deviceRepository, never()).save(any());
    }

    @Test
    void resolveLoginDevice_unseenDevice_createsAndFlagsNew() {
        when(requestContext.deviceId()).thenReturn("client-abc");
        when(requestContext.userAgent()).thenReturn(
                "Mozilla/5.0 (Windows NT 10.0) Chrome/120.0 Safari/537.36");
        when(requestContext.clientIp()).thenReturn("203.0.113.5");
        when(deviceRepository.findByUserIdUserAndClientDeviceId(USER_ID, "client-abc"))
                .thenReturn(Optional.empty());
        when(deviceRepository.save(any(Device.class))).thenAnswer(i -> i.getArgument(0));

        DeviceLoginOutcome outcome = deviceService.resolveLoginDevice(user());

        assertThat(outcome.isNew()).isTrue();
        assertThat(outcome.device().getClientDeviceId()).isEqualTo("client-abc");
        assertThat(outcome.device().getDeviceName()).isEqualTo("Chrome on Windows");
        assertThat(outcome.device().getIpAddress()).isEqualTo("203.0.113.5");
        // The uid is NOT NULL and this is the path that creates a device on every first sign-in,
        // so forgetting it here would fail the login itself. A mock will not say so.
        assertThat(outcome.device().getUid()).isNotBlank();
    }

    @Test
    void resolveLoginDevice_knownDevice_updatesAndKeepsName() {
        Device existing = ownedDevice(7L, "client-abc");
        existing.setDeviceName("My laptop"); // user-renamed; must survive re-login
        when(requestContext.deviceId()).thenReturn("client-abc");
        when(requestContext.userAgent()).thenReturn(
                "Mozilla/5.0 (Windows NT 10.0) Chrome/120.0 Safari/537.36");
        when(requestContext.trustedClientIp()).thenReturn("203.0.113.9");
        when(deviceRepository.findByUserIdUserAndClientDeviceId(USER_ID, "client-abc"))
                .thenReturn(Optional.of(existing));
        when(deviceRepository.save(any(Device.class))).thenAnswer(i -> i.getArgument(0));

        DeviceLoginOutcome outcome = deviceService.resolveLoginDevice(user());

        assertThat(outcome.isNew()).isFalse();
        assertThat(outcome.device().getDeviceName()).isEqualTo("My laptop");
        assertThat(outcome.device().getIpAddress()).isEqualTo("203.0.113.9");
    }

    @Test
    void resolveLoginDevice_knownDeviceUntrustedHop_keepsStoredIp() {
        Device existing = ownedDevice(7L, "client-abc");
        existing.setIpAddress("203.0.113.9");
        when(requestContext.deviceId()).thenReturn("client-abc");
        when(requestContext.userAgent()).thenReturn(
                "Mozilla/5.0 (Windows NT 10.0) Chrome/120.0 Safari/537.36");
        when(requestContext.trustedClientIp()).thenReturn(null);
        when(deviceRepository.findByUserIdUserAndClientDeviceId(USER_ID, "client-abc"))
                .thenReturn(Optional.of(existing));
        when(deviceRepository.save(any(Device.class))).thenAnswer(i -> i.getArgument(0));

        DeviceLoginOutcome outcome = deviceService.resolveLoginDevice(user());

        // Infrastructure's address must not replace the user's.
        assertThat(outcome.device().getIpAddress()).isEqualTo("203.0.113.9");
    }

    @Test
    void resolveLoginDevice_removedDeviceSignsInAgain_flagsNewAndResetsName() {
        Device removed = ownedDevice(7L, "client-abc");
        removed.setIsActive(false);
        removed.setDeviceName("My laptop");
        when(requestContext.deviceId()).thenReturn("client-abc");
        when(requestContext.userAgent()).thenReturn(
                "Mozilla/5.0 (Windows NT 10.0) Chrome/120.0 Safari/537.36");
        when(deviceRepository.findByUserIdUserAndClientDeviceId(USER_ID, "client-abc"))
                .thenReturn(Optional.of(removed));
        when(deviceRepository.save(any(Device.class))).thenAnswer(i -> i.getArgument(0));

        DeviceLoginOutcome outcome = deviceService.resolveLoginDevice(user());

        // Flagged new so the caller alerts and audits the return of a device the user removed.
        assertThat(outcome.isNew()).isTrue();
        assertThat(outcome.device().getIsActive()).isTrue();
        assertThat(outcome.device().getDeviceName()).isEqualTo("Chrome on Windows");
    }

    // --- recordActivity ---

    @Test
    void recordActivity_trustedHop_updatesIpAndLastUsed() {
        Device device = ownedDevice(7L, "client-abc");
        device.setIpAddress("203.0.113.9");
        device.setLastUsed(LocalDateTime.now(ZoneOffset.UTC).minusDays(1));
        when(requestContext.trustedClientIp()).thenReturn("198.51.100.4");

        deviceService.recordActivity(device);

        assertThat(device.getIpAddress()).isEqualTo("198.51.100.4");
        assertThat(device.getLastUsed()).isAfter(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        verify(deviceRepository).save(device);
    }

    @Test
    void recordActivity_untrustedHop_keepsIpButStillAdvancesLastUsed() {
        Device device = ownedDevice(7L, "client-abc");
        device.setIpAddress("203.0.113.9");
        device.setLastUsed(LocalDateTime.now(ZoneOffset.UTC).minusDays(1));
        when(requestContext.trustedClientIp()).thenReturn(null);

        deviceService.recordActivity(device);

        assertThat(device.getIpAddress()).isEqualTo("203.0.113.9");
        assertThat(device.getLastUsed()).isAfter(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
    }

    // --- listMyDevices ---

    @Test
    void listMyDevices_flagsActiveSessionAndCurrentDevice() {
        Device current = ownedDevice(1L, "client-current");
        Device other = ownedDevice(2L, "client-other");
        when(refreshTokenRepository.findActiveDeviceIds(eq(USER_ID), any())).thenReturn(List.of(1L));
        when(requestContext.deviceId()).thenReturn("client-current");
        when(deviceRepository.findByUserIdUserAndIsActiveTrue(USER_ID))
                .thenReturn(List.of(current, other));

        List<MyDeviceResponse> result = deviceService.listMyDevices(USER_ID);

        MyDeviceResponse currentResponse = result.getFirst();
        assertThat(currentResponse.isActiveSession()).isTrue();
        assertThat(currentResponse.isCurrentDevice()).isTrue();
        MyDeviceResponse otherResponse = result.get(1);
        assertThat(otherResponse.isActiveSession()).isFalse();
        assertThat(otherResponse.isCurrentDevice()).isFalse();
    }

    @Test
    void listMyDevices_always_saysWhichDevicesHoldAPushAddress() {
        Device subscribedSignedOut = ownedDevice(1L, "client-phone");
        Device signedInNoPush = ownedDevice(2L, "client-laptop");
        when(refreshTokenRepository.findActiveDeviceIds(eq(USER_ID), any())).thenReturn(List.of(2L));
        when(pushSubscriptionRepository.findDeviceIdsWithSubscription(USER_ID)).thenReturn(List.of(1L));
        when(deviceRepository.findByUserIdUserAndIsActiveTrue(USER_ID))
                .thenReturn(List.of(subscribedSignedOut, signedInNoPush));

        List<MyDeviceResponse> result = deviceService.listMyDevices(USER_ID);

        // The two flags are independent: logout keeps the address, so a signed-out device still
        // holds one and a signed-in device need not.
        assertThat(result).extracting(MyDeviceResponse::isPushEnabled).containsExactly(true, false);
        assertThat(result).extracting(MyDeviceResponse::isActiveSession).containsExactly(false, true);
    }

    // --- logoutMyDevice / deleteMyDevice / renameMyDevice ---

    @Test
    void logoutMyDevice_owned_revokesSessions() {
        Device device = ownedDevice(7L, "c");
        callerOwns(device);

        deviceService.logoutMyDevice(USER_ID, device.getUid());

        verify(refreshTokenRepository).revokeAllByDeviceId(7L);
        verify(auditLogService).recordAccountEvent(eq(USER_ID), eq(AuditAction.SESSION_REVOKED), anyString());
    }

    @Test
    void logoutMyDevice_notTheCallersOrRemoved_throws() {
        when(deviceRepository.findByUidAndUserIdUserAndIsActiveTrue("dev-uid-7", USER_ID))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> deviceService.logoutMyDevice(USER_ID, "dev-uid-7"))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(refreshTokenRepository, never()).revokeAllByDeviceId(any());
    }

    @Test
    void logoutMyDevice_always_looksTheDeviceUpScopedToTheCaller() {
        Device device = ownedDevice(7L, "c");
        callerOwns(device);

        deviceService.logoutMyDevice(USER_ID, device.getUid());

        // Ownership and the soft-delete filter are the query's, so nothing may reach a device
        // through the unscoped finder and check afterwards. A mock cannot apply the predicates
        // themselves - what it can prove is that no path asks for a device without them.
        verify(deviceRepository).findByUidAndUserIdUserAndIsActiveTrue(device.getUid(), USER_ID);
        verify(deviceRepository, never()).findById(any());
    }

    @Test
    void deleteMyDevice_owned_softDeletesAndRevokes() {
        Device device = ownedDevice(7L, "c");
        callerOwns(device);

        deviceService.deleteMyDevice(USER_ID, device.getUid());

        assertThat(device.getIsActive()).isFalse();
        verify(deviceRepository).save(device);
        verify(refreshTokenRepository).revokeAllByDeviceId(7L);
        verify(deviceRepository, never()).findById(any());
        verify(auditLogService).recordAccountEvent(eq(USER_ID), eq(AuditAction.DEVICE_REMOVED), anyString());
    }

    @Test
    void renameMyDevice_owned_updatesName() {
        Device device = ownedDevice(7L, "c");
        callerOwns(device);
        when(deviceRepository.save(any(Device.class))).thenAnswer(i -> i.getArgument(0));
        when(refreshTokenRepository.findActiveDeviceIds(eq(USER_ID), any())).thenReturn(List.of());

        MyDeviceResponse response = deviceService.renameMyDevice(USER_ID, device.getUid(), "Work PC");

        assertThat(device.getDeviceName()).isEqualTo("Work PC");
        assertThat(response.getDeviceName()).isEqualTo("Work PC");
        // The device is named by its uid on the way out too, never by the row id.
        assertThat(response.getUid()).isEqualTo(device.getUid());
        verify(deviceRepository, never()).findById(any());
    }

    @Test
    void renameMyDevice_devicePushEnabled_keepsTheFlagSet() {
        Device device = ownedDevice(7L, "c");
        callerOwns(device);
        when(deviceRepository.save(any(Device.class))).thenAnswer(i -> i.getArgument(0));
        when(refreshTokenRepository.findActiveDeviceIds(eq(USER_ID), any())).thenReturn(List.of());
        when(pushSubscriptionRepository.findDeviceIdsWithSubscription(USER_ID)).thenReturn(List.of(7L));

        MyDeviceResponse response = deviceService.renameMyDevice(USER_ID, device.getUid(), "Work PC");

        // Unanswered here, a rename would publish push as off until the next list read.
        assertThat(response.isPushEnabled()).isTrue();
    }

    // --- deleteAllMyDevices ---

    @Test
    void deleteAllMyDevices_withDevices_deactivatesAllAndRevokesEverySession() {
        Device phone = ownedDevice(7L, "client-phone");
        Device laptop = ownedDevice(8L, "client-laptop");
        when(deviceRepository.findByUserIdUserAndIsActiveTrue(USER_ID)).thenReturn(List.of(phone, laptop));

        deviceService.deleteAllMyDevices(USER_ID);

        assertThat(phone.getIsActive()).isFalse();
        assertThat(laptop.getIsActive()).isFalse();
        verify(deviceRepository).saveAll(List.of(phone, laptop));
        verify(refreshTokenRepository).revokeAllByUserId(USER_ID);
        verify(auditLogService)
                .recordAccountEvent(eq(USER_ID), eq(AuditAction.ALL_DEVICES_REMOVED), anyString());
    }

    @Test
    void deleteAllMyDevices_noDevices_stillRevokesEverySession() {
        when(deviceRepository.findByUserIdUserAndIsActiveTrue(USER_ID)).thenReturn(List.of());

        deviceService.deleteAllMyDevices(USER_ID);

        // A session can outlive its device row (a legacy token has none), so the revoke is not
        // conditional on there being devices to remove.
        verify(refreshTokenRepository).revokeAllByUserId(USER_ID);
    }

    @Test
    void deleteAllMyDevices_oneDevice_revokesByUserNotByDevice() {
        Device only = ownedDevice(7L, "client-phone");
        when(deviceRepository.findByUserIdUserAndIsActiveTrue(USER_ID)).thenReturn(List.of(only));

        deviceService.deleteAllMyDevices(USER_ID);

        verify(refreshTokenRepository, never()).revokeAllByDeviceId(any());
    }

    @Test
    void deleteMyDevice_always_dropsItsPushSubscriptionToo() {
        Device device = ownedDevice(1L, "client-1");
        callerOwns(device);

        deviceService.deleteMyDevice(USER_ID, device.getUid());

        // Signing in revives a removed device's row on purpose, so a surviving subscription
        // would quietly restore push to a device its owner removed.
        verify(pushSubscriptionRepository).deleteByDeviceIds(List.of(1L));
    }

    @Test
    void deleteAllMyDevices_always_dropsEveryPushSubscription() {
        when(deviceRepository.findByUserIdUserAndIsActiveTrue(USER_ID))
                .thenReturn(List.of(ownedDevice(1L, "client-1"), ownedDevice(2L, "client-2")));

        deviceService.deleteAllMyDevices(USER_ID);

        verify(pushSubscriptionRepository).deleteByDeviceIds(List.of(1L, 2L));
    }

    @Test
    void logoutMyDevice_always_keepsThePushSubscription() {
        Device device = ownedDevice(1L, "client-1");
        callerOwns(device);

        deviceService.logoutMyDevice(USER_ID, device.getUid());

        // Logging out is not "not this device": signing back in on that browser resumes push
        // with no second permission prompt. The session check is what keeps it quiet meanwhile.
        verify(pushSubscriptionRepository, never()).deleteByDeviceIds(any());
    }
}
