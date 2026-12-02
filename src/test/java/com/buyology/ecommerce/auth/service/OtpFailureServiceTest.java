package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.EmailOtp.OtpType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * The count of wrong codes per address, across codes. The block has to stay short, because anyone can
 * burn guesses against an address they do not own, and a long block would stop its owner resetting a
 * password. An hour takes guessing from thousands of tries a day to 240 without that.
 */
class OtpFailureServiceTest {

    private static final String EMAIL = "someone@example.com";

    private final Map<String, Long> redisValues = new HashMap<>();

    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final OtpFailureService service = new OtpFailureService(redis);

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
            service.recordFailure(EMAIL, OtpType.PASSWORD_RESET);
        }
    }

    @Test
    void anAddressIsNotBlockedBeforeTheLimit() {
        fail(9);

        assertFalse(service.isBlocked(EMAIL, OtpType.PASSWORD_RESET));
    }

    @Test
    void theLimitBlocksAnAddress() {
        fail(10);

        assertTrue(service.isBlocked(EMAIL, OtpType.PASSWORD_RESET));
    }

    @Test
    void theAddressIsMatchedWhateverItsCase() {
        fail(10);

        assertTrue(service.isBlocked("  Someone@Example.COM ", OtpType.PASSWORD_RESET));
    }

    @Test
    void theFlowsAreCountedApart() {
        fail(10);

        assertFalse(service.isBlocked(EMAIL, OtpType.SIGNUP));
    }

    @Test
    void theBlockExpiresByItself() {
        fail(1);

        verify(redis).expire(anyString(), eq(Duration.ofHours(1)));
    }

    @Test
    void aCounterThatLostItsExpiryGetsOneBackRatherThanBlockingForever() {
        when(redis.getExpire(anyString())).thenReturn(-1L);

        fail(2);

        verify(redis, times(2)).expire(anyString(), any(Duration.class));
    }

    @Test
    void aCounterWithAnExpiryKeepsIt() {
        // A fixed window: further failures must not keep sliding the block forward.
        when(redis.getExpire(anyString())).thenReturn(1200L);

        fail(3);

        verify(redis, never()).expire(anyString(), any(Duration.class));
    }

    @Test
    void clearingStartsTheCountAgain() {
        fail(10);
        doAnswer(call -> redisValues.remove(call.<String>getArgument(0)) != null).when(redis).delete(anyString());

        service.clear(EMAIL, OtpType.PASSWORD_RESET);

        assertFalse(service.isBlocked(EMAIL, OtpType.PASSWORD_RESET));
    }

    @Test
    void theRawAddressIsNotWrittenToRedis() {
        fail(1);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(values).increment(key.capture());
        assertFalse(key.getValue().contains("someone"));
    }

    @Test
    void aRedisOutageDoesNotStopAnyoneResettingAPassword() {
        // The per-code limit and the cooldown live in the database and still hold.
        when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("down"));
        when(values.increment(anyString())).thenThrow(new RedisConnectionFailureException("down"));
        doThrow(new RedisConnectionFailureException("down")).when(redis).delete(anyString());

        assertFalse(service.isBlocked(EMAIL, OtpType.PASSWORD_RESET));
        assertDoesNotThrow(() -> service.recordFailure(EMAIL, OtpType.PASSWORD_RESET));
        assertDoesNotThrow(() -> service.clear(EMAIL, OtpType.PASSWORD_RESET));
    }
}
