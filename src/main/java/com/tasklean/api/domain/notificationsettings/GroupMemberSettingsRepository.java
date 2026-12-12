package com.tasklean.api.domain.notificationsettings;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/** Per-membership settings rows, addressed by the membership they belong to. */
public interface GroupMemberSettingsRepository extends JpaRepository<GroupMemberSettings, Long> {

    Optional<GroupMemberSettings> findByGroupMemberIdGroupMember(Long groupMemberId);
}
