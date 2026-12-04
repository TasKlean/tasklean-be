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

    Optional<Device> findByUserIdUserAndClientDeviceId(Long userId, String clientDeviceId);
}
