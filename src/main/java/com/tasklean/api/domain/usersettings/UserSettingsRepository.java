package com.tasklean.api.domain.usersettings;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Data access for per-user UI settings — one row per user, looked up by the owning user's id. */
@Repository
public interface UserSettingsRepository extends JpaRepository<UserSettings, Long> {

    Optional<UserSettings> findByUserIdUser(Long userId);

    /**
     * The settings rows of several accounts at once, for a fan-out that must not read one per
     * recipient. Accounts that have never saved anything simply have no row.
     *
     * @param userIds the accounts to read
     * @return the rows that exist, in no particular order
     */
    List<UserSettings> findByUserIdUserIn(Collection<Long> userIds);
}
