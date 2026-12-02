package com.buyology.ecommerce.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Each correct password issues a new ticket with five fresh guesses, so the per-ticket limit alone never
 * ends. This count belongs to the account. Only someone who already has the password can run it up, so
 * unlike the OTP count it cannot be used to keep a stranger out.
 */
class MfaTicketAccountLimitTest {

    private final Map<String, Long> redisValues = new HashMap<>();

    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final MfaTicketService service = new MfaTicketService(redis);
    private final UUID account = UUID.randomUUID();

    @BeforeEach
    void anInMemoryRedis() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.increment(anyString())).thenAnswer(call -> redisValues.merge(call.getArgument(0), 1L, Long::sum));
        when(values.get(anyString())).thenAnswer(call -> {
            Long value = redisValues.get(call.<String>getArgument(0));
            return value == null ? null : value.toString();
        });
        when(redis.getExpire(anyString())).thenReturn(-1L);
    }

    private void fail(int times) {
        for (int i = 0; i < times; i++) {
            service.recordAccountFailure(account);
        }
    }

    @Test
    void anAccountIsNotLockedBeforeTheLimit() {
        fail(9);

        assertFalse(service.isAccountLocked(account));
    }

    @Test
    void theLimitLocksTheAccountWhateverTicketTheFailuresCameFrom() {
        fail(10);

        assertTrue(service.isAccountLocked(account));
    }

    @Test
    void otherAccountsAreNotAffected() {
        fail(10);

        assertFalse(service.isAccountLocked(UUID.randomUUID()));
    }

    @Test
    void theLockExpiresByItself() {
        fail(1);

        verify(redis).expire(anyString(), eq(Duration.ofHours(1)));
    }

    @Test
    void laterFailuresDoNotSlideTheWindow() {
        when(redis.getExpire(anyString())).thenReturn(1200L);

        fail(3);

        verify(redis, never()).expire(anyString(), any(Duration.class));
    }

    @Test
    void clearingStartsTheCountAgain() {
        fail(10);
        doAnswer(call -> redisValues.remove(call.<String>getArgument(0)) != null).when(redis).delete(anyString());

        service.clearAccountFailures(account);

        assertFalse(service.isAccountLocked(account));
    }
}
