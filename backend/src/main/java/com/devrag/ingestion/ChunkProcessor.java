package com.devrag.ingestion;

import com.devrag.ingestion.chunk.Chunker;
import com.devrag.ingestion.embed.ResilientEmbeddingWriter;
import com.devrag.ingestion.internal.IngestMetrics;
import com.devrag.ingestion.write.VectorStoreWriter;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Single processing path for a chunk: Qdrant pre-check → embed+write (with Resilience4j). Called by
 * KafkaConsumer (async path) and IngestRunner (sync path via ingest.async=false).
 */
@Slf4j
@Component
@Profile({"produce", "consume"})
public class ChunkProcessor {

    private final ResilientEmbeddingWriter embeddingWriter;
    private final VectorStoreWriter writer;
    private final IngestMetrics metrics;

    public ChunkProcessor(
            ResilientEmbeddingWriter embeddingWriter,
            VectorStoreWriter writer,
            IngestMetrics metrics) {
        this.embeddingWriter = embeddingWriter;
        this.writer = writer;
        this.metrics = metrics;
    }

    public void process(Document doc) {
        var chunkId = doc.getId();
        var contentHash = (String) doc.getMetadata().get(Chunker.CONTENT_HASH_KEY);
        if (embeddingWriter.isUpToDate(chunkId, contentHash)) {
            return;
        }
        embeddingWriter.executeWithResilience(() -> writer.write(List.of(doc)));
        // Shared by sync + consumer triggers: one count per chunk that survived embed + write,
        // regardless of how it was dispatched.
        metrics.chunkEmbedded();
        var text = doc.getText();
        log.debug("Processed chunk id={} chars={}", chunkId, text != null ? text.length() : 0);
    }
}
