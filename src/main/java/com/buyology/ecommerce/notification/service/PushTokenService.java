package com.buyology.ecommerce.notification.service;

import com.buyology.ecommerce.notification.domain.UserPushToken;
import com.buyology.ecommerce.notification.domain.UserPushToken.DeviceType;
import com.buyology.ecommerce.notification.repository.UserPushTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Which account a device's push token belongs to.
 *
 * <p>A phone has one push token, and it must only ever receive the pushes of the account signed in on it.
 * Two gaps broke that. Registering keyed on (user, device type) only, so when someone else signed in on
 * the same phone the previous account kept its row and its order updates kept arriving there. And the app
 * removes its token at sign-out with its access token, which is refused once that token has expired, so a
 * signed-out phone kept receiving the account's pushes. Registering now takes the token away from every
 * other account, and each registration remembers the sign-in session it was made under, so the sign-out
 * (which the app sends with its refresh cookie) can remove it without a working access token.
 */
@Service
public class PushTokenService {

    private static final Logger log = LoggerFactory.getLogger(PushTokenService.class);

    private final UserPushTokenRepository tokens;

    public PushTokenService(UserPushTokenRepository tokens) {
        this.tokens = tokens;
    }

    /**
     * Registers this device's token for the user, under the sign-in session the request was made in
     * ({@code sessionId}, null when the access token names none).
     */
    @Transactional
    public void register(UUID userId, UUID sessionId, String fcmToken, DeviceType deviceType) {
        int taken = tokens.deleteHeldByOthers(fcmToken, userId, deviceType);
        if (taken > 0) {
            log.info("[Push] Device token moved to userId={} from {} other registration(s)", userId, taken);
        }
        UserPushToken row = tokens.findByUserIdAndDeviceType(userId, deviceType).orElseGet(() -> {
            UserPushToken created = new UserPushToken();
            created.setUserId(userId);
            created.setDeviceType(deviceType);
            return created;
        });
        row.setFcmToken(fcmToken);
        row.setSessionId(sessionId);
        tokens.save(row);
    }

    /** Removes the user's token for one device type (the app's own sign-out call, with a live token). */
    @Transactional
    public void unregister(UUID userId, DeviceType deviceType) {
        tokens.findByUserIdAndDeviceType(userId, deviceType).ifPresent(tokens::delete);
    }

    /**
     * Removes what a signed-out session left on its device.
     *
     * <p>The tokens registered under that session go. A phone that registered before sessions were
     * recorded (V96) has a token that names none and cannot be told apart from the user's other phone;
     * when a live mobile session signs out and owns no token of its own, the user's unbound tokens go
     * instead. Only for a live session, so an old copied refresh token cannot be used to switch off the
     * pushes of another phone. That phone gets its token back the next time its app opens.
     *
     * @return how many registrations were removed
     */
    @Transactional
    public int forgetSession(UUID userId, UUID sessionId, boolean mobileSession, boolean liveSession) {
        if (userId == null) {
            return 0;
        }
        int removed = sessionId == null ? 0 : tokens.deleteByUserIdAndSessionId(userId, sessionId);
        if (removed == 0 && mobileSession && liveSession) {
            removed = tokens.deleteUnboundByUserId(userId);
        }
        if (removed > 0) {
            log.info("[Push] Removed {} push token(s) of userId={} at sign-out", removed, userId);
        }
        return removed;
    }
}
