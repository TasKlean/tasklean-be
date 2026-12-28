package com.tasklean.api.domain.pushsubscription;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Push addresses: one per device, and which of them a notification may actually be sent to. */
public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, Long> {

    /**
     * Finds a device's subscription, whatever state the device is in. Used to replace one rather
     * than to deliver to it, so it deliberately asks nothing about the session.
     *
     * @param deviceId the device's internal id
     * @return the subscription, if that device has one
     */
    Optional<PushSubscription> findByDeviceIdDevice(Long deviceId);

    /**
     * Every address a push may be delivered to for these people.
     *
     * <p>Two conditions, and both are the point. The device row must be active, so a removed device
     * stops being reachable; and it must still hold a live refresh token, because logout revokes
     * tokens and touches neither the device row nor the subscription - without this a signed-out
     * device would keep receiving pushes. It is asked here rather than mirrored onto a column
     * because eight paths revoke a token and a ninth needs no code at all: one simply expires.
     *
     * <p>One query for a whole roster, not one per recipient: this runs on every notification
     * raised, which is the busiest path in the application.
     *
     * @param userIds the recipients' internal ids
     * @param now     the current time; a token expiring before it is already dead
     * @return the deliverable subscriptions, each with its device loaded
     */
    @Query("SELECT ps FROM PushSubscription ps JOIN FETCH ps.device d "
            + "WHERE d.user.idUser IN :userIds AND d.isActive = true "
            + "AND EXISTS (SELECT 1 FROM RefreshToken rt WHERE rt.device = d "
            + "AND rt.isRevoked = false AND rt.expiresAt > :now)")
    List<PushSubscription> findDeliverableForUsers(@Param("userIds") Collection<Long> userIds,
                                                   @Param("now") LocalDateTime now);

    /**
     * Addresses belonging to devices nobody has signed in on for a while.
     *
     * <p>The mirror of {@link #findDeliverableForUsers}: no live refresh token, and nothing has
     * replaced the row since the cutoff. Both halves are needed - the token test alone would catch
     * somebody who signed out yesterday, and the date alone would catch a device in daily use whose
     * address simply has not changed.
     *
     * <p>Ordered by id so each batch resumes where the last ended.
     *
     * @param before the cutoff; a row touched since then is left alone
     * @param now    the current time, for deciding which refresh tokens are still live
     * @param limit  how many to return, so one transaction stays short
     * @return the internal ids of the subscriptions to drop
     */
    @Query("SELECT ps.idPushSubscription FROM PushSubscription ps "
            + "WHERE ps.dateUpdated < :before "
            + "AND NOT EXISTS (SELECT 1 FROM RefreshToken rt WHERE rt.device = ps.device "
            + "AND rt.isRevoked = false AND rt.expiresAt > :now) "
            + "ORDER BY ps.idPushSubscription")
    List<Long> findAbandonedIds(@Param("before") LocalDateTime before,
                                @Param("now") LocalDateTime now, Limit limit);

    /**
     * The ids of a user's devices that hold a push address.
     *
     * <p>A set query rather than an association, exactly as a live session is answered: {@code
     * Device} owns no inverse side, and adding a nullable lazy one-to-one to it would be queried
     * per row anyway - Hibernate cannot proxy a to-one that may be absent.
     *
     * @param userId the user's internal id
     * @return the device ids with a stored address
     */
    @Query("SELECT ps.device.idDevice FROM PushSubscription ps WHERE ps.device.user.idUser = :userId")
    List<Long> findDeviceIdsWithSubscription(@Param("userId") Long userId);

    /**
     * Deletes the subscriptions with these ids.
     *
     * @param ids the subscriptions to remove
     * @return how many rows were removed
     */
    @Modifying
    @Query("DELETE FROM PushSubscription ps WHERE ps.idPushSubscription IN :ids")
    int deleteByIds(@Param("ids") List<Long> ids);

    /**
     * Deletes the subscriptions of these devices.
     *
     * @param deviceIds the devices being removed
     * @return how many subscriptions went with them
     */
    @Modifying
    @Query("DELETE FROM PushSubscription ps WHERE ps.device.idDevice IN :deviceIds")
    int deleteByDeviceIds(@Param("deviceIds") Collection<Long> deviceIds);
}
