package com.devrag.api;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Cluster-wide daily quota on {@code cloud}: a single Redis counter {@code
 * devrag:quota:{yyyy-MM-dd}} (UTC) incremented per request, so the cap holds across all Cloud Run
 * instances. The key is given a 25h TTL on first increment, so it self-expires a comfortable margin
 * past midnight (no cleanup job). Uses the autoconfigured Spring Data {@link StringRedisTemplate} —
 * the same Redis endpoint as chat memory. Fail-open: any Redis error allows the request (the per-IP
 * rate limit remains as a floor).
 */
@Slf4j
@Component
@Profile("cloud")
class RedisDailyQuota implements DailyQuota {

    private static final String KEY_PREFIX = "devrag:quota:";
    private static final Duration KEY_TTL = Duration.ofHours(25);

    private final StringRedisTemplate redis;
    private final long dailyMax;

    RedisDailyQuota(
            StringRedisTemplate redis,
            @Value("${app.security.public-api.daily-max:1000}") long dailyMax) {
        this.redis = redis;
        this.dailyMax = dailyMax;
    }

    @Override
    public boolean tryConsume() {
        String key = KEY_PREFIX + LocalDate.now(ZoneOffset.UTC);
        try {
            @Nullable Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1L) {
                redis.expire(key, KEY_TTL);
            }
            return count == null || count <= dailyMax;
        } catch (RuntimeException e) {
            log.warn("daily-quota check failed (fail-open) err={}", e.getMessage());
            return true;
        }
    }
}
