package com.tasklean.api.domain.device;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/** Data access for user devices, keyed by user, by uid and by the client's own device id. */
@Repository
public interface DeviceRepository extends JpaRepository<Device, Long> {

    List<Device> findByUserIdUserAndIsActiveTrue(Long userId);

    // Ownership and the soft-delete filter are both in the query: a device the caller removed must
    // stop being reachable by its uid, not merely stop being listed.
    Optional<Device> findByUidAndUserIdUserAndIsActiveTrue(String uid, Long userId);

    boolean existsByDeviceToken(String deviceToken);

    /**
     * A device by the id its client sends, ignoring is_active: the pair is unique, so a removed
     * device has to reuse its row on the next sign-in rather than get a second one.
     *
     * @param userId         the owner
     * @param clientDeviceId the client-supplied identifier
     * @return the device, active or not
     */
    Optional<Device> findByUserIdUserAndClientDeviceId(Long userId, String clientDeviceId);

    /**
     * The same lookup, but only while the device is still the caller's. Activity must never be
     * written back to a device its owner removed, however long its access token stays valid.
     *
     * @param userId         the owner
     * @param clientDeviceId the client-supplied identifier
     * @return the device, or empty if it was removed
     */
    Optional<Device> findByUserIdUserAndClientDeviceIdAndIsActiveTrue(Long userId,
                                                                      String clientDeviceId);
}
