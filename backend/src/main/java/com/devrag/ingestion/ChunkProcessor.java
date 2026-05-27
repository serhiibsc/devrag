package com.devrag.ingestion;

import com.devrag.ingestion.embed.EmbeddingService;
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

    private final EmbeddingService embeddingService;
    private final VectorStoreWriter writer;

    public ChunkProcessor(EmbeddingService embeddingService, VectorStoreWriter writer) {
        this.embeddingService = embeddingService;
        this.writer = writer;
    }

    public void process(Document doc) {
        var chunkId = doc.getId();
        if (embeddingService.exists(chunkId)) {
            return;
        }
        embeddingService.executeWithResilience(() -> writer.write(List.of(doc)));
        var text = doc.getText();
        log.debug("Processed chunk id={} chars={}", chunkId, text != null ? text.length() : 0);
    }
}
