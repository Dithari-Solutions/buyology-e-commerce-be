package com.buyology.ecommerce.notification.repository;

import com.buyology.ecommerce.notification.domain.UserPushToken;
import com.buyology.ecommerce.notification.domain.UserPushToken.DeviceType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserPushTokenRepository extends JpaRepository<UserPushToken, UUID> {

    List<UserPushToken> findByUserId(UUID userId);

    Optional<UserPushToken> findByUserIdAndDeviceType(UUID userId, DeviceType deviceType);

    void deleteByFcmToken(String fcmToken);

    /**
     * Removes a device token from every row but the (user, device type) one about to hold it: the phone
     * now belongs to whoever registers it, and every other account must stop pushing to it.
     */
    @Modifying
    @Query("DELETE FROM UserPushToken t WHERE t.fcmToken = :fcmToken "
            + "AND (t.userId <> :userId OR t.deviceType <> :deviceType)")
    int deleteHeldByOthers(@Param("fcmToken") String fcmToken,
                           @Param("userId") UUID userId,
                           @Param("deviceType") DeviceType deviceType);

    /** Removes what a user's devices registered under one sign-in session. */
    @Modifying
    @Query("DELETE FROM UserPushToken t WHERE t.userId = :userId AND t.sessionId = :sessionId")
    int deleteByUserIdAndSessionId(@Param("userId") UUID userId, @Param("sessionId") UUID sessionId);

    /** Removes a user's registrations that name no session: those from before V96. */
    @Modifying
    @Query("DELETE FROM UserPushToken t WHERE t.userId = :userId AND t.sessionId IS NULL")
    int deleteUnboundByUserId(@Param("userId") UUID userId);
}
