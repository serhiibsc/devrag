package com.devrag.agent.internal.routing;

import com.devrag.common.CorpusIds;

/**
 * Structured output from {@link CorpusRouter} — which corpus a query should target in {@code
 * "auto"} mode (ADR-017). The {@code corpusId} feeds {@code corpus.id} in {@code
 * PreRetrievalPlanner}; {@code rationale} is for log triage.
 *
 * <p>Normalised: a null/blank {@code corpusId} defaults to {@link CorpusIds#DEFAULT} (the safe
 * fallback when the router is unsure), {@code confidence} is clamped to {@code [0.0, 1.0]}, and
 * {@code rationale} is never null. {@link CorpusRouter} additionally rejects any id outside the
 * routable set.
 */
public record CorpusDecision(String corpusId, double confidence, String rationale) {

    public CorpusDecision {
        if (corpusId == null || corpusId.isBlank()) {
            corpusId = CorpusIds.DEFAULT;
        }
        if (rationale == null) {
            rationale = "";
        }
        confidence = Math.max(0.0, Math.min(1.0, confidence));
    }
}
