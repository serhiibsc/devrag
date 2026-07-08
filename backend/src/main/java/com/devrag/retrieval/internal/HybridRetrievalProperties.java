package com.devrag.retrieval.internal;

import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Query-side hybrid-retrieval switch ({@code app.rag.hybrid.*}, ADR-017 D3). {@code corpora} lists
 * the corpus ids served from their blue-green {@code _h} collection via the raw Query API (dense +
 * sparse prefetch → server-side RRF); everything else stays on the dense Spring AI path. This is
 * the serving flip: re-ingest → validate → add the corpus here → retire the old collection. {@code
 * prefetchLimit} is each prefetch leg's candidate depth before fusion — larger = better recall for
 * the fused top-K, at a mild latency cost.
 */
@Validated
@ConfigurationProperties("app.rag.hybrid")
public record HybridRetrievalProperties(
        @DefaultValue List<String> corpora,
        @DefaultValue("50") @Min(1) int prefetchLimit,
        @DefaultValue("12") @Min(1) int minTopK) {

    boolean isHybrid(String corpusId) {
        return corpora.contains(corpusId);
    }

    /**
     * Retrieval-depth floor for hybrid corpora — measured (2026-07-08, drama): RRF's equal-weight
     * fusion trades head precision for tail recall, so hybrid recall@8 (71%) sits BELOW dense (79%)
     * while recall@12 (89%) and @16 (95%) break the dense ceiling. A caller's smaller topK is
     * raised to this floor; larger passes through.
     */
    int effectiveTopK(int requested) {
        return Math.max(requested, minTopK);
    }
}
