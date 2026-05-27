package com.devrag.ingestion.embed;

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.qdrant.client.PointIdFactory;
import io.qdrant.client.QdrantClient;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Pre-checks Qdrant for an existing point before embedding (invariant 10). Decorates the
 * embedding+write action with Resilience4j rate limiter and retry (20 rps, 3 attempts).
 */
@Slf4j
@Component
@Profile({"produce", "consume"})
public class EmbeddingService {

    private final QdrantClient qdrantClient;
    private final String collectionName;
    private final RateLimiter rateLimiter;
    private final Retry retry;

    public EmbeddingService(
            QdrantClient qdrantClient,
            @Value("${spring.ai.vectorstore.qdrant.collection-name:devrag}")
                    String collectionName) {
        this.qdrantClient = qdrantClient;
        this.collectionName = collectionName;

        this.rateLimiter =
                RateLimiter.of(
                        "embedding",
                        RateLimiterConfig.custom()
                                .limitForPeriod(20)
                                .limitRefreshPeriod(Duration.ofSeconds(1))
                                .timeoutDuration(Duration.ofSeconds(30))
                                .build());

        this.retry =
                Retry.of(
                        "embedding",
                        RetryConfig.custom()
                                .maxAttempts(3)
                                .waitDuration(Duration.ofSeconds(2))
                                .build());
    }

    /**
     * Returns true if the Qdrant collection already contains a point with this UUID. Uses raw
     * Qdrant client for a read-side existence check (ADR-007 allows this for reads).
     */
    public boolean exists(String chunkId) {
        try {
            var pts =
                    qdrantClient
                            .retrieveAsync(
                                    collectionName,
                                    List.of(PointIdFactory.id(UUID.fromString(chunkId))),
                                    false,
                                    false,
                                    null)
                            .get();
            var found = !pts.isEmpty();
            if (found) {
                log.debug("skip: already exists id={}", chunkId);
            }
            return found;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during Qdrant pre-check", e);
        } catch (ExecutionException e) {
            log.debug("Qdrant pre-check: {} ({})", chunkId, e.getCause().getMessage());
            return false;
        }
    }

    /**
     * Wraps the embedding+write action with rate-limiter (outer) and retry (inner). Any unchecked
     * exception from the action will be retried up to 3 times.
     */
    public void executeWithResilience(Runnable action) {
        Retry.decorateRunnable(retry, RateLimiter.decorateRunnable(rateLimiter, action)).run();
    }
}
