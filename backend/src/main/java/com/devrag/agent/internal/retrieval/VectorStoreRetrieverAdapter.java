package com.devrag.agent.internal.retrieval;

import com.devrag.agent.CorpusKeys;
import com.devrag.agent.RagRetrievalProperties;
import com.devrag.agent.RoutingKeys;
import com.devrag.common.CorpusIds;
import com.devrag.retrieval.FilterSpec;
import com.devrag.retrieval.RetrievalService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.stereotype.Component;

/**
 * {@link DocumentRetriever} adapter over the retrieval module's {@link RetrievalService}, so
 * vector-store lookups stay encapsulated there. Reads {@code routing.topK} and the optional {@code
 * routing.minScore} override from {@code query.context()} at retrieve-time (precedence resolved
 * upstream by {@code PreRetrievalClassificationAdvisor} / {@code RagService}); this is the single
 * read-site for both. Each falls back to its configured default when absent.
 */
@Component("innerRetriever")
public class VectorStoreRetrieverAdapter implements DocumentRetriever {

    private final RetrievalService retrievalService;
    private final int defaultTopK;
    private final double similarityThreshold;

    public VectorStoreRetrieverAdapter(
            RetrievalService retrievalService, RagRetrievalProperties props) {
        this.retrievalService = retrievalService;
        this.defaultTopK = props.topK();
        this.similarityThreshold = props.similarityThreshold();
    }

    @Override
    public List<Document> retrieve(Query query) {
        int topK = resolveTopK(query.context(), defaultTopK);
        double minScore = resolveMinScore(query.context(), similarityThreshold);
        var corpusId = resolveCorpus(query.context());
        var filter = resolveFilter(query.context());

        return retrievalService.retrieve(query.text(), topK, minScore, corpusId, filter).stream()
                .map(
                        chunk ->
                                Document.builder()
                                        .id(chunk.id())
                                        .text(chunk.text())
                                        .metadata(withCorpus(chunk.metadata(), corpusId))
                                        .score(chunk.score())
                                        .build())
                .toList();
    }

    /**
     * Stamps the retrieved corpus onto the chunk metadata (which arrives immutable) so downstream —
     * RRF fusion, citations, and the auto-mode "Sources" chip — can tell which corpus each document
     * of a mixed cross-corpus result came from.
     */
    private static Map<String, Object> withCorpus(Map<String, Object> metadata, String corpusId) {
        var copy = new HashMap<String, Object>(metadata);
        copy.put(CorpusKeys.DOC_CORPUS, corpusId);
        return copy;
    }

    private static int resolveTopK(Map<String, Object> context, int fallback) {
        var raw = context.get(RoutingKeys.CTX_TOP_K);
        return raw instanceof Integer i ? i : fallback;
    }

    /**
     * Per-request {@code routing.minScore} override, clamped to {@code [0,1]}; else the default.
     */
    private static double resolveMinScore(Map<String, Object> context, double fallback) {
        var raw = context.get(RoutingKeys.CTX_MIN_SCORE);
        return raw instanceof Number n ? Math.clamp(n.doubleValue(), 0.0, 1.0) : fallback;
    }

    /** Per-request {@code corpus.id} (explicit or router-resolved); else the default corpus. */
    private static String resolveCorpus(Map<String, Object> context) {
        var raw = context.get(CorpusKeys.CTX_CORPUS);
        return raw instanceof String s && !s.isBlank() ? s : CorpusIds.DEFAULT;
    }

    /** Per-request metadata {@code corpus.filter}; else no filter. */
    private static FilterSpec resolveFilter(Map<String, Object> context) {
        var raw = context.get(CorpusKeys.CTX_FILTER);
        return raw instanceof FilterSpec f ? f : FilterSpec.none();
    }
}
