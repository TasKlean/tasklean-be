package com.tasklean.api.domain.notificationsettings;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Per-membership settings rows, addressed by the membership they belong to. */
public interface GroupMemberSettingsRepository extends JpaRepository<GroupMemberSettings, Long> {

    Optional<GroupMemberSettings> findByGroupMemberIdGroupMember(Long groupMemberId);

    /**
     * The settings rows of several memberships at once, for a fan-out that must not read one per
     * recipient. Memberships that have never silenced anything have no row.
     *
     * @param groupMemberIds the memberships to read
     * @return the rows that exist, in no particular order
     */
    List<GroupMemberSettings> findByGroupMemberIdGroupMemberIn(Collection<Long> groupMemberIds);
}
