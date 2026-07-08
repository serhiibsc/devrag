package com.devrag.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.devrag.ingestion.embed.ResilientEmbeddingWriter;
import com.devrag.ingestion.internal.IngestMetrics;
import com.devrag.ingestion.write.VectorStoreWriter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;

class ChunkProcessorTest {

    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final IngestMetrics metrics = new IngestMetrics(registry);
    private final ResilientEmbeddingWriter embeddingWriter = mock(ResilientEmbeddingWriter.class);
    private final VectorStore vectorStore = mock(VectorStore.class);
    private final VectorStoreWriter writer =
            new VectorStoreWriter(vectorStore, metrics, Optional.empty());
    private final ChunkProcessor processor = new ChunkProcessor(embeddingWriter, writer, metrics);

    private static Document doc() {
        return new Document(
                "id-1", "some chunk text", Map.of("file_path", "a.adoc", "content_hash", "hash-1"));
    }

    private double count(String name) {
        return registry.get(name).counter().count();
    }

    @Test
    void countsEmbedWriteAndEmbeddedOnce_whenNewChunk() {
        when(embeddingWriter.isUpToDate("id-1", "hash-1")).thenReturn(false);
        doAnswer(
                        inv -> {
                            ((Runnable) inv.getArgument(0)).run();
                            return null;
                        })
                .when(embeddingWriter)
                .executeWithResilience(any());

        processor.process(doc());

        verify(vectorStore).add(anyList());
        assertThat(count("devrag.ingest.embed.api.calls")).isEqualTo(1.0);
        assertThat(count("devrag.ingest.qdrant.writes")).isEqualTo(1.0);
        assertThat(count("devrag.ingest.chunks.embedded")).isEqualTo(1.0);
    }

    @Test
    void countsNothing_whenChunkUpToDate() {
        when(embeddingWriter.isUpToDate("id-1", "hash-1")).thenReturn(true);

        processor.process(doc());

        verify(vectorStore, never()).add(anyList());
        assertThat(count("devrag.ingest.chunks.embedded")).isZero();
        assertThat(count("devrag.ingest.embed.api.calls")).isZero();
        assertThat(count("devrag.ingest.qdrant.writes")).isZero();
    }
}
