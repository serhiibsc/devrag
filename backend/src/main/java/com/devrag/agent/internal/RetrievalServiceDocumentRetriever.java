package com.devrag.agent.internal;

import com.devrag.retrieval.RetrievalService;
import java.util.List;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Spring AI {@link DocumentRetriever} adapter backed by the retrieval module's named interface
 * {@link RetrievalService}. Wired into the {@link RetrievalAugmentationAdvisor} so vector-store
 * lookups stay encapsulated in the retrieval module (per ADR-010 / invariant 15).
 */
@Component
public class RetrievalServiceDocumentRetriever implements DocumentRetriever {

    private final RetrievalService retrievalService;
    private final int topK;
    private final double similarityThreshold;

    public RetrievalServiceDocumentRetriever(
            RetrievalService retrievalService,
            @Value("${app.rag.top-k:5}") int topK,
            @Value("${app.rag.similarity-threshold:0.5}") double similarityThreshold) {
        this.retrievalService = retrievalService;
        this.topK = topK;
        this.similarityThreshold = similarityThreshold;
    }

    @Override
    public List<Document> retrieve(Query query) {
        return retrievalService.retrieve(query.text(), topK, similarityThreshold).stream()
                .map(
                        chunk ->
                                Document.builder()
                                        .id(chunk.id())
                                        .text(chunk.text())
                                        .metadata(chunk.metadata())
                                        .score(chunk.score())
                                        .build())
                .toList();
    }
}
