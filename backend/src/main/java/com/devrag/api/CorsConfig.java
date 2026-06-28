package com.devrag.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Browser CORS for the React UI (ADR-015 D7.8). Scoped to {@code /api/**} only — the {@code /mcp}
 * endpoint is server-to-server and intentionally excluded. Origin is env-driven ({@code
 * app.cors.allowed-origin}); local default is the Vite dev server.
 */
@Configuration
class CorsConfig implements WebMvcConfigurer {

    private final String allowedOrigin;

    CorsConfig(@Value("${app.cors.allowed-origin}") String allowedOrigin) {
        this.allowedOrigin = allowedOrigin;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins(allowedOrigin)
                .allowedMethods("GET", "POST", "DELETE", "OPTIONS")
                .allowedHeaders("Content-Type", "X-Session-Id", "X-Browser-Id", "X-Correlation-Id")
                .exposedHeaders("X-Correlation-Id")
                .allowCredentials(false);
    }
}
