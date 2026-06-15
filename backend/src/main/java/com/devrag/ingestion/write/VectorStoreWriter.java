package com.devrag.ingestion.write;

import com.devrag.ingestion.internal.IngestMetrics;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Thin facade over VectorStore.add() — all writes must pass through here (invariant 9). */
@Slf4j
@Component
@Profile({"produce", "consume"})
public class VectorStoreWriter {

    private final VectorStore vectorStore;
    private final IngestMetrics metrics;

    public VectorStoreWriter(VectorStore vectorStore, IngestMetrics metrics) {
        this.vectorStore = vectorStore;
        this.metrics = metrics;
    }

    public void write(List<Document> docs) {
        // VectorStore.add embeds then upserts: the embed model call happens inside this call, so
        // count it per attempt (Resilience4j retries re-enter write() → re-embed).
        metrics.embedApiCall();
        vectorStore.add(docs);
        metrics.qdrantWrite();
        log.debug("Wrote {} document(s) to vector store", docs.size());
    }
}
