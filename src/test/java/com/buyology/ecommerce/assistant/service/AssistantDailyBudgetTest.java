package com.buyology.ecommerce.assistant.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AssistantDailyBudgetTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);

    @BeforeEach
    void wireRedis() {
        when(redis.opsForValue()).thenReturn(values);
    }

    @Test
    void spendsUpToTheLimitAndThenRefuses() {
        when(values.increment(anyString())).thenReturn(1L, 2L, 3L, 4L);
        AssistantDailyBudget budget = new AssistantDailyBudget(redis, 3);

        assertThat(budget.tryConsume()).isTrue();
        assertThat(budget.tryConsume()).isTrue();
        assertThat(budget.tryConsume()).isTrue();
        assertThat(budget.tryConsume()).isFalse();
    }

    @Test
    void oneCounterPerUtcDaySharedByEveryReplica() {
        when(values.increment(anyString())).thenReturn(2L);

        new AssistantDailyBudget(redis, 10).tryConsume();

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(values).increment(key.capture());
        assertThat(key.getValue()).isEqualTo("assistant:budget:" + LocalDate.now(ZoneOffset.UTC));
    }

    @Test
    void theCounterExpiresSetOnFirstUseOnly() {
        when(values.increment(anyString())).thenReturn(1L, 2L);
        AssistantDailyBudget budget = new AssistantDailyBudget(redis, 10);

        budget.tryConsume();
        budget.tryConsume();

        verify(redis, times(1)).expire(anyString(), any(Duration.class));
    }

    @Test
    void failsClosedWhenRedisIsDown() {
        when(values.increment(anyString())).thenThrow(new RedisConnectionFailureException("down"));

        assertThat(new AssistantDailyBudget(redis, 10).tryConsume()).isFalse();
    }

    @Test
    void failsClosedWhenTheCountComesBackEmpty() {
        when(values.increment(anyString())).thenReturn(null);

        assertThat(new AssistantDailyBudget(redis, 10).tryConsume()).isFalse();
    }

    @Test
    void zeroSwitchesItOffWithoutTouchingRedis() {
        assertThat(new AssistantDailyBudget(redis, 0).tryConsume()).isTrue();

        verifyNoInteractions(values);
        verify(redis, never()).opsForValue();
    }

    /** A setting that stops at application-prod.properties never reaches the container. */
    @Test
    void theSettingReachesTheContainer() throws IOException {
        String compose = Files.readString(Path.of("docker-compose.app.yml"));
        // The production settings file's template: every key the servers' settings file may set.
        String template = Files.readString(Path.of("deploy/backend.env.example"));
        String properties = Files.readString(Path.of("src/main/resources/application-prod.properties"));

        assertThat(properties).contains("assistant.max-messages-per-day=${ASSISTANT_MAX_MESSAGES_PER_DAY:5000}");
        assertThat(compose).contains("ASSISTANT_MAX_MESSAGES_PER_DAY: ${ASSISTANT_MAX_MESSAGES_PER_DAY:-5000}");
        assertThat(template).contains("\nASSISTANT_MAX_MESSAGES_PER_DAY='5000'\n");
    }
}
