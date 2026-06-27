package com.devrag.ingestion.embed;

import com.devrag.ingestion.chunk.Chunker;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.qdrant.client.PointIdFactory;
import io.qdrant.client.QdrantClient;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Pre-checks Qdrant for an existing point before embedding. Decorates the embedding+write action
 * with a Resilience4j rate limiter and retry; the limits are externalized to {@link
 * EmbedResilienceProperties} ({@code ingest.embed.resilience.*}).
 */
@Slf4j
@Component
@Profile({"produce", "consume"})
public class ResilientEmbeddingWriter {

    private final QdrantClient qdrantClient;
    private final String collectionName;
    private final RateLimiter rateLimiter;
    private final Retry retry;

    public ResilientEmbeddingWriter(
            QdrantClient qdrantClient,
            @Value("${spring.ai.vectorstore.qdrant.collection-name:devrag}") String collectionName,
            EmbedResilienceProperties props) {
        this.qdrantClient = qdrantClient;
        this.collectionName = collectionName;

        this.rateLimiter =
                RateLimiter.of(
                        "embedding",
                        RateLimiterConfig.custom()
                                .limitForPeriod(props.limitForPeriod())
                                .limitRefreshPeriod(props.limitRefreshPeriod())
                                .timeoutDuration(props.timeout())
                                .build());

        this.retry =
                Retry.of(
                        "embedding",
                        RetryConfig.custom()
                                .maxAttempts(props.maxAttempts())
                                .waitDuration(props.waitDuration())
                                .build());
    }

    /**
     * Returns true when the Qdrant point is already current — it exists AND its stored {@code
     * content_hash} payload matches {@code contentHash} (#8). A missing point, or a differing hash
     * (the source chunk was edited), returns false so the chunk is re-embedded and UPSERTED onto
     * the same stable point id — refreshing stale content with no orphan. Read-side raw Qdrant
     * access is allowed for reads; the payload is fetched (vectors are not).
     */
    public boolean isUpToDate(String chunkId, @Nullable String contentHash) {
        var pointId =
                PointIdFactory.id(UUID.fromString(Objects.requireNonNull(chunkId, "chunkId")));
        try {
            var pts =
                    qdrantClient
                            .retrieveAsync(collectionName, List.of(pointId), true, false, null)
                            .get();
            if (pts.isEmpty()) {
                return false;
            }
            var stored = pts.get(0).getPayloadMap().get(Chunker.CONTENT_HASH_KEY);
            boolean current =
                    stored != null
                            && contentHash != null
                            && contentHash.equals(stored.getStringValue());
            if (current) {
                log.debug("skip: up-to-date id={}", chunkId);
            } else {
                log.debug("re-embed: content changed or new id={}", chunkId);
            }
            return current;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during Qdrant pre-check", e);
        } catch (ExecutionException e) {
            var cause = e.getCause();
            log.debug(
                    "Qdrant pre-check: {} ({})",
                    chunkId,
                    cause != null ? cause.getMessage() : e.getMessage());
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
