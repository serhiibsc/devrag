package com.devrag.ingestion.write;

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

    public VectorStoreWriter(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    public void write(List<Document> docs) {
        vectorStore.add(docs);
        log.debug("Wrote {} document(s) to vector store", docs.size());
    }
}
