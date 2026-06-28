package com.devrag.api;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Per-process daily quota off {@code cloud} — a single in-memory counter that rolls over at UTC
 * midnight. Counterpart to {@link RedisDailyQuota}; adequate for local/dev where there is no shared
 * Redis and no public exposure.
 */
@Component
@Profile("!cloud")
class InMemoryDailyQuota implements DailyQuota {

    private record DayCount(LocalDate day, long count) {}

    private final AtomicReference<DayCount> state =
            new AtomicReference<>(new DayCount(LocalDate.now(ZoneOffset.UTC), 0L));
    private final long dailyMax;

    InMemoryDailyQuota(@Value("${app.security.public-api.daily-max:1000}") long dailyMax) {
        this.dailyMax = dailyMax;
    }

    @Override
    public boolean tryConsume() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        DayCount updated =
                state.updateAndGet(
                        c ->
                                c.day().equals(today)
                                        ? new DayCount(today, c.count() + 1)
                                        : new DayCount(today, 1L));
        return updated.count() <= dailyMax;
    }
}
