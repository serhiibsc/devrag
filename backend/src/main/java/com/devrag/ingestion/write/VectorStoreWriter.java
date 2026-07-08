package com.devrag.ingestion.write;

import com.devrag.ingestion.internal.IngestMetrics;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Thin facade over the vector write path — all writes must pass through here (invariant 9). Dense
 * corpora write via Spring AI {@code VectorStore.add()}; when {@code ingest.hybrid.enabled=true}
 * the {@link HybridUpsertWriter} bean exists and the write routes to the raw-client named-vector
 * upsert instead (the documented invariant-9 exception — ADR-017 D3).
 */
@Slf4j
@Component
@Profile({"produce", "consume"})
public class VectorStoreWriter {

    private final VectorStore vectorStore;
    private final IngestMetrics metrics;
    private final Optional<HybridUpsertWriter> hybridWriter;

    public VectorStoreWriter(
            VectorStore vectorStore,
            IngestMetrics metrics,
            Optional<HybridUpsertWriter> hybridWriter) {
        this.vectorStore = vectorStore;
        this.metrics = metrics;
        this.hybridWriter = hybridWriter;
    }

    public void write(List<Document> docs) {
        // Both branches embed then upsert: the embed model call happens inside this call, so
        // count it per attempt (Resilience4j retries re-enter write() → re-embed).
        metrics.embedApiCall();
        if (hybridWriter.isPresent()) {
            hybridWriter.get().write(docs);
        } else {
            vectorStore.add(docs);
        }
        metrics.qdrantWrite();
        log.debug(
                "Wrote {} document(s) to vector store ({})",
                docs.size(),
                hybridWriter.isPresent() ? "hybrid" : "dense");
    }
}
