package com.devrag.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.handler.MappedInterceptor;

/**
 * Wires {@link PublicApiRateLimitInterceptor} onto the answer endpoints only ({@code /api/query*})
 * — the expensive LLM surface; the sidebar endpoints are left ungated. Toggle off with {@code
 * app.security.public-api.enabled=false}.
 *
 * <p>Exposed as a {@link MappedInterceptor} bean from a plain {@code @Configuration} (not a {@code
 * WebMvcConfigurer}) so it's auto-detected by the full app yet never dragged into
 * {@code @WebMvcTest} slices, which would then demand the non-web {@link DailyQuota} bean.
 */
@Configuration
@ConditionalOnProperty(
        prefix = "app.security.public-api",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
class PublicApiSecurityConfig {

    @Bean
    MappedInterceptor publicApiRateLimitInterceptor(
            DailyQuota dailyQuota,
            @Value("${app.security.public-api.per-ip-per-minute:20}") int perIpPerMinute) {
        return new MappedInterceptor(
                new String[] {"/api/query", "/api/query/**"},
                new PublicApiRateLimitInterceptor(dailyQuota, perIpPerMinute));
    }
}
