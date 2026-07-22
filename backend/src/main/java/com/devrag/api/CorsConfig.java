package com.devrag.api;

import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Browser CORS for the React UI. Scoped to {@code /api/**} only — {@code /mcp} is server-to-server
 * and excluded. Origin is env-driven ({@code app.cors.allowed-origin}, local default = Vite dev
 * server); comma-separated because a Cloud Run service answers at both URL formats and the browser
 * sends whichever it loaded from.
 */
@Configuration
class CorsConfig implements WebMvcConfigurer {

    private final String[] allowedOrigins;

    CorsConfig(@Value("${app.cors.allowed-origin}") String allowedOrigin) {
        this.allowedOrigins =
                Arrays.stream(allowedOrigin.split(",")).map(String::trim).toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods("GET", "POST", "DELETE", "OPTIONS")
                .allowedHeaders("Content-Type", "X-Session-Id", "X-Browser-Id", "X-Correlation-Id")
                .exposedHeaders("X-Correlation-Id")
                .allowCredentials(false);
    }
}
