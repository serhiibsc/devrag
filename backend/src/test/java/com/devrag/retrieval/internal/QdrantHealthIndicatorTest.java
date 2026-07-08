package com.devrag.retrieval.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.common.util.concurrent.Futures;
import io.qdrant.client.QdrantClient;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

class QdrantHealthIndicatorTest {

    @Test
    void upWhenListCollectionsSucceeds() {
        var client = mock(QdrantClient.class);
        when(client.listCollectionsAsync(any(Duration.class)))
                .thenReturn(
                        Futures.immediateFuture(List.of("devrag_oai_1536", "devrag_drama_1536")));

        var health = new QdrantHealthIndicator(client).health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("collections", 2);
    }

    @Test
    void downWhenClientFails() {
        var client = mock(QdrantClient.class);
        when(client.listCollectionsAsync(any(Duration.class)))
                .thenReturn(
                        Futures.immediateFailedFuture(new IllegalStateException("unreachable")));

        var health = new QdrantHealthIndicator(client).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsKey("error");
    }
}
