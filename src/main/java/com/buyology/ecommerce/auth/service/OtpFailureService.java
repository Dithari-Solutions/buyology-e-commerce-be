package com.buyology.ecommerce.auth.service;

import java.time.Duration;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.buyology.ecommerce.auth.domain.EmailOtp.OtpType;
import com.buyology.ecommerce.common.utils.SecurityUtils;

/**
 * Counts wrong one-time codes per email address, across codes.
 *
 * <p>A code allows five guesses, but that limit dies with the code, so asking for a new one started it
 * again and an address could be guessed at for as long as anyone cared to try. This count outlives the
 * code and blocks both new codes and further guesses.
 *
 * <p>The block is an hour, not a day, because the count is on an address and anyone can run it up without
 * owning that address. A long block would be a way to stop someone resetting their own password. An hour
 * still holds an attacker to 240 guesses a day, and sign-in with a known password is never affected.
 *
 * <p>Redis failures are treated as "not blocked". The limits that live in the database still hold through
 * an outage, and an outage must not stop people getting back into their accounts.
 */
@Service
public class OtpFailureService {

    private static final Logger log = LoggerFactory.getLogger(OtpFailureService.class);

    private static final int MAX_FAILURES = 10;
    private static final Duration WINDOW = Duration.ofHours(1);
    private static final String PREFIX = "otp:fail:";

    private final StringRedisTemplate redis;

    public OtpFailureService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public boolean isBlocked(String email, OtpType type) {
        try {
            String failures = redis.opsForValue().get(key(email, type));
            return failures != null && Long.parseLong(failures) >= MAX_FAILURES;
        } catch (RuntimeException e) {
            log.warn("OtpFailureService Redis failure (isBlocked treated as false): {}", e.getMessage());
            return false;
        }
    }

    public void recordFailure(String email, OtpType type) {
        String key = key(email, type);
        try {
            redis.opsForValue().increment(key);
            // Set only when there is none, so later failures cannot slide the block forward, and a
            // counter that lost its expiry to a crash between these two calls cannot block for good.
            Long secondsLeft = redis.getExpire(key);
            if (secondsLeft == null || secondsLeft < 0) {
                redis.expire(key, WINDOW);
            }
        } catch (RuntimeException e) {
            log.warn("OtpFailureService Redis failure (recordFailure ignored): {}", e.getMessage());
        }
    }

    public void clear(String email, OtpType type) {
        try {
            redis.delete(key(email, type));
        } catch (RuntimeException e) {
            log.warn("OtpFailureService Redis failure (clear ignored): {}", e.getMessage());
        }
    }

    private static String key(String email, OtpType type) {
        return PREFIX + type + ":" + SecurityUtils.sha256Hex(email.trim().toLowerCase(Locale.ROOT));
    }
}
