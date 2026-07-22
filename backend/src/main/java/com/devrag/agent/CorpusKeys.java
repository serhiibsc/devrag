package com.devrag.agent;

/**
 * Public {@code corpus.*} advisor-context keys. In the named-interface package so they cross the
 * module boundary cleanly. Both ride the advisor → {@code Query.context()} copy (like {@code
 * routing.minScore}), so neither needs {@code ContextRegistry} registration.
 */
public final class CorpusKeys {

    private CorpusKeys() {}

    /** The corpus id the retriever should target (String); absent → {@code CorpusIds.DEFAULT}. */
    public static final String CTX_CORPUS = "corpus.id";

    /**
     * The metadata {@code FilterSpec} the retriever should apply (object value); absent → no
     * filter. Inherited by multi-hop sub-queries via the per-sub context copy.
     */
    public static final String CTX_FILTER = "corpus.filter";

    /**
     * Federated per-sub-query plans ({@code List<SubQueryPlan>}) — each carries the corpus the
     * router chose and its inferred (drama) filter. Written by {@code PreRetrievalPlanner} only in
     * auto mode when the query fans out to &gt;1 sub-query; {@code MultiHopRetriever} routes each
     * accordingly. Absent otherwise (the single {@link #CTX_CORPUS} applies).
     */
    public static final String CTX_SUB_PLANS = "corpus.subPlans";

    /**
     * {@code Document.metadata} key (NOT an advisor-context key) stamping which corpus a retrieved
     * chunk came from — written at retrieve-time, preserved through RRF fusion, so the citation
     * layer can tell a cross-corpus result apart (the auto-mode "Sources" chip is their distinct
     * set). Derived from the documents, which reach both sync and streaming (the context doesn't).
     */
    public static final String DOC_CORPUS = "corpus";
}
