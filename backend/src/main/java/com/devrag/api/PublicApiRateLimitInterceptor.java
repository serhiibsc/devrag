package com.devrag.api;

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Bounds worst-case spend on the public, unauthenticated answer surface ({@code /api/query*}) with
 * two layers, both → HTTP 429 (ADR-017 — cost protection, not access control; the demo stays open):
 *
 * <ol>
 *   <li><b>Per-IP rate limit</b> (in-memory Resilience4j {@link RateLimiter}, keyed by client IP
 *       via {@code X-Forwarded-For} on Cloud Run) — stops a single abuser hammering the endpoint.
 *   <li><b>Global daily quota</b> ({@link DailyQuota}, Redis-shared on {@code cloud}) — caps total
 *       daily LLM spend regardless of caller count.
 * </ol>
 *
 * <p>Rate limit is checked first (cheap, local) so a throttled caller doesn't consume daily quota.
 * Note: the per-IP limiter registry grows one entry per distinct IP — acceptable at demo scale.
 */
@Slf4j
class PublicApiRateLimitInterceptor implements HandlerInterceptor {

    private final RateLimiterRegistry registry;
    private final DailyQuota dailyQuota;

    PublicApiRateLimitInterceptor(DailyQuota dailyQuota, int perIpPerMinute) {
        this.dailyQuota = dailyQuota;
        // timeoutDuration = 0 → acquirePermission() returns immediately (no blocking wait).
        this.registry =
                RateLimiterRegistry.of(
                        RateLimiterConfig.custom()
                                .limitForPeriod(perIpPerMinute)
                                .limitRefreshPeriod(Duration.ofMinutes(1))
                                .timeoutDuration(Duration.ZERO)
                                .build());
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String ip = clientIp(request);
        if (!registry.rateLimiter(ip).acquirePermission()) {
            log.debug("rate-limited ip={} uri={}", ip, request.getRequestURI());
            return reject(response, "Rate limit exceeded — slow down and try again shortly.", 60);
        }
        if (!dailyQuota.tryConsume()) {
            log.info("daily-quota exhausted uri={}", request.getRequestURI());
            return reject(
                    response,
                    "Daily query limit reached for this public demo. Try again tomorrow.",
                    3600);
        }
        return true;
    }

    /**
     * First hop of {@code X-Forwarded-For} (the real client behind Cloud Run), else the socket IP.
     */
    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma >= 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        String remote = request.getRemoteAddr();
        return remote == null ? "unknown" : remote;
    }

    private static boolean reject(
            HttpServletResponse response, String message, int retryAfterSeconds) throws Exception {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader(HttpHeaders.RETRY_AFTER, Integer.toString(retryAfterSeconds));
        response.getWriter().write("{\"error\":\"" + message + "\"}");
        return false;
    }
}
