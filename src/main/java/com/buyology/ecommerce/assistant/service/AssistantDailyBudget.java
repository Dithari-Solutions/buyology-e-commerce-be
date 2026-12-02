package com.buyology.ecommerce.assistant.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * The ceiling on paid model calls per day, across every replica.
 *
 * <p>POST /api/assistant/chat is public and every message is a call the business pays for. The
 * other limits all key on something a script controls: the per-visitor cap on an id the client
 * makes up, the per-conversation cap on a conversation it can start afresh, and the rate limiter on
 * an address. None of them can say "that is enough for today", so this does, and it is what turns
 * the worst case from an open tap into one bounded day of spend.
 *
 * <p>Like {@code PhoneVerificationGuard} this fails CLOSED: if we cannot count, we do not spend. The
 * cost is a Redis outage switching the assistant off, which is why the caller answers with a
 * friendly reply and not an error.
 */
@Service
public class AssistantDailyBudget {

    private static final Logger log = LoggerFactory.getLogger(AssistantDailyBudget.class);

    private static final String KEY_PREFIX = "assistant:budget:";
    /** Past the end of the UTC day it counts, so a key cannot lapse while it is still in use. */
    private static final Duration KEY_TTL = Duration.ofHours(25);

    private final StringRedisTemplate redis;
    private final long maxMessagesPerDay;

    public AssistantDailyBudget(StringRedisTemplate redis,
                                @Value("${assistant.max-messages-per-day:5000}") long maxMessagesPerDay) {
        this.redis = redis;
        this.maxMessagesPerDay = maxMessagesPerDay;
    }

    /** Spends one message from today's budget, and says whether there was one to spend. */
    public boolean tryConsume() {
        if (maxMessagesPerDay <= 0) {
            return true;
        }
        String key = KEY_PREFIX + LocalDate.now(ZoneOffset.UTC);
        Long used;
        try {
            used = redis.opsForValue().increment(key);
            if (used != null && used == 1L) {
                redis.expire(key, KEY_TTL);
            }
        } catch (RuntimeException e) {
            log.error("[ASSISTANT] Redis unavailable, refusing to spend on a model call: {}", e.getMessage());
            return false;
        }
        if (used == null) {
            return false;
        }
        if (used == maxMessagesPerDay + 1) {
            // Once a day, not once per refused message: this is the line worth alerting on.
            log.warn("[ASSISTANT] Daily budget of {} messages is spent. Refusing until midnight UTC.",
                    maxMessagesPerDay);
        }
        return used <= maxMessagesPerDay;
    }
}
