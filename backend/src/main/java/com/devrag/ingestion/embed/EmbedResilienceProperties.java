package com.devrag.ingestion.embed;

import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code ingest.embed.resilience.*} tuning for the embedding-write Resilience4j decorators
 * (previously hard-coded in {@link ResilientEmbeddingWriter}). Defaults preserve the prior
 * behavior: a 20-permits/second rate limit with a 30s acquire timeout, and 3 attempts spaced 2s
 * apart on retry. Externalized so the limits can be tuned per profile (e.g. lower in CI / DLT
 * testing) without recompiling.
 */
@Validated
@ConfigurationProperties("ingest.embed.resilience")
record EmbedResilienceProperties(
        @DefaultValue("20") @Min(1) int limitForPeriod,
        @DefaultValue("1s") Duration limitRefreshPeriod,
        @DefaultValue("30s") Duration timeout,
        @DefaultValue("3") @Min(1) int maxAttempts,
        @DefaultValue("2s") Duration waitDuration) {}
