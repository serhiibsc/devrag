package com.devrag.agent.internal;

import com.devrag.agent.RoutingKeys;
import com.devrag.retrieval.RetrievalService;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * {@link DocumentRetriever} adapter over the retrieval module's {@link RetrievalService}, so
 * vector-store lookups stay encapsulated there (ADR-010 / invariant 15). Reads {@code routing.topK}
 * from {@code query.context()} at retrieve-time (precedence is resolved upstream by {@code
 * PreRetrievalClassificationAdvisor}); this is the single read-site.
 */
// Named component avoids Spotless/Checkstyle annotation-location conflict (a standalone
// @Qualifier line: Spotless wants it inline, Checkstyle wants it alone). Inject via
// @Qualifier("innerRetriever") — matches this bean name.
@Component("innerRetriever")
public class RetrievalServiceDocumentRetriever implements DocumentRetriever {

    private final RetrievalService retrievalService;
    private final int defaultTopK;
    private final double similarityThreshold;

    public RetrievalServiceDocumentRetriever(
            RetrievalService retrievalService,
            @Value("${app.rag.top-k:5}") int defaultTopK,
            @Value("${app.rag.similarity-threshold:0.5}") double similarityThreshold) {
        this.retrievalService = retrievalService;
        this.defaultTopK = defaultTopK;
        this.similarityThreshold = similarityThreshold;
    }

    @Override
    public List<Document> retrieve(Query query) {
        int topK = resolveTopK(query.context(), defaultTopK);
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

    /** Reads {@code routing.topK}; missing or non-Integer falls back to {@code defaultTopK}. */
    private static int resolveTopK(Map<String, Object> context, int fallback) {
        Object raw = context.get(RoutingKeys.CTX_TOP_K);
        return raw instanceof Integer i ? i : fallback;
    }
}
