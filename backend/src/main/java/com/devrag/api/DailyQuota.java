package com.devrag.api;

/**
 * Global cap on answer requests per UTC day — the primary cost control on the public demo surface,
 * bounding worst-case LLM spend regardless of caller count. Redis-shared on {@code cloud} ({@link
 * RedisDailyQuota}), per-process off it ({@link InMemoryDailyQuota}). Fail-open: a quota-store
 * outage degrades the cap, never takes down the demo (the per-IP rate limit still applies).
 */
interface DailyQuota {

    /** Counts one request against today's quota; {@code true} if still within the daily cap. */
    boolean tryConsume();
}
