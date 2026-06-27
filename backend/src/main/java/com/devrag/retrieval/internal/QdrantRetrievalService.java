package com.devrag.retrieval.internal;

import static com.devrag.common.Mdc.CORRELATION_ID;

import com.devrag.retrieval.RetrievalService;
import com.devrag.retrieval.RetrievedChunk;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Component;

@Slf4j
@Component
class QdrantRetrievalService implements RetrievalService {

    private final VectorStore vectorStore;

    QdrantRetrievalService(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    @Override
    public List<RetrievedChunk> retrieve(String query, int topK, double minScore) {
        log.debug(
                "Retrieving chunks query='{}' topK={} minScore={} correlationId={}",
                query,
                topK,
                minScore,
                MDC.get(CORRELATION_ID));

        var request =
                SearchRequest.builder()
                        .query(query)
                        .topK(topK)
                        .similarityThreshold(minScore)
                        .build();

        var docs = vectorStore.similaritySearch(request);

        var chunks =
                docs.stream()
                        .map(
                                doc ->
                                        new RetrievedChunk(
                                                doc.getId(),
                                                java.util.Objects.requireNonNullElse(
                                                        doc.getText(), ""),
                                                Map.copyOf(doc.getMetadata()),
                                                doc.getScore() != null ? doc.getScore() : 0.0))
                        .toList();

        log.debug("Retrieved {} chunks correlationId={}", chunks.size(), MDC.get(CORRELATION_ID));
        return chunks;
    }
}
