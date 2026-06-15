package com.devrag.retrieval.internal;

import io.qdrant.client.QdrantClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Qdrant liveness probe surfaced on {@code /actuator/health} (registered as {@code qdrant}). Lives
 * in the retrieval module — the sole owner of the Qdrant client (invariant 15). A lightweight
 * list-collections round-trip decides UP vs DOWN; the call carries a short gRPC deadline so a
 * stalled Qdrant cannot hang the health endpoint.
 */
@Slf4j
@Component
class QdrantHealthIndicator implements HealthIndicator {

    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private final QdrantClient qdrantClient;

    QdrantHealthIndicator(QdrantClient qdrantClient) {
        this.qdrantClient = qdrantClient;
    }

    @Override
    public Health health() {
        try {
            List<String> collections = qdrantClient.listCollectionsAsync(TIMEOUT).get();
            return Health.up().withDetail("collections", collections.size()).build();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Health.down(e).build();
        } catch (ExecutionException e) {
            var cause = e.getCause() != null ? e.getCause() : e;
            log.warn("Qdrant health check failed: {}", cause.getMessage());
            return Health.down(cause).build();
        } catch (RuntimeException e) {
            log.warn("Qdrant health check failed: {}", e.getMessage());
            return Health.down(e).build();
        }
    }
}
