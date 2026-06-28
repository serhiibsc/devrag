package com.devrag.api;

/**
 * Global cap on answer requests per UTC day — the primary cost control on the public,
 * unauthenticated demo surface (ADR-017): it bounds worst-case LLM spend regardless of which/how
 * many callers hit it. Redis-backed and shared across instances on {@code cloud} ({@link
 * RedisDailyQuota}); a per-process counter off it ({@link InMemoryDailyQuota}). Fail-open by
 * contract — a quota-store outage must degrade the cap, never take down the demo (the per-IP rate
 * limit still applies).
 */
interface DailyQuota {

    /** Counts one request against today's quota; {@code true} if still within the daily cap. */
    boolean tryConsume();
}
