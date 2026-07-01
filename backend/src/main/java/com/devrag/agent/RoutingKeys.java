package com.devrag.agent;

/**
 * Public {@code routing.*} advisor-context / MDC keys (ADR-013). In the named-interface package
 * (not {@code .internal}) so {@code DevRagApplication} can register them for Reactor propagation
 * without piercing the module boundary.
 */
public final class RoutingKeys {

    private RoutingKeys() {}

    /**
     * The resolved {@code topK} the retriever should use on the SINGLE-HOP path. On the multi-hop
     * path this value is not used for sub-query retrieval: {@code MultiHopRetriever} overrides each
     * sub-query with {@code perSubTopK} (see {@link #SRC_MULTIHOP_SUB}), so the classifier's {@code
     * topK} applies only when the query was not decomposed (≤1 sub-query).
     */
    public static final String CTX_TOP_K = "routing.topK";

    /**
     * Optional per-request similarity-threshold override (REST body {@code minScore}). Read by
     * {@code VectorStoreRetrieverAdapter}; absent → the configured default applies. Carried in the
     * advisor context only (not registered for MDC), and inherited by multi-hop sub-queries.
     */
    public static final String CTX_MIN_SCORE = "routing.minScore";

    /** The classifier's label (when the router ran). */
    public static final String CTX_LABEL = "routing.label";

    /** Provenance of the topK decision: one of the {@code SRC_*} values below. */
    public static final String CTX_SOURCE = "routing.source";

    public static final String SRC_EXPLICIT = "explicit";
    public static final String SRC_ROUTER = "router";
    public static final String SRC_DEFAULT = "default";

    /**
     * Stamped on each per-sub-query context by {@code MultiHopRetriever}: the sub-query's {@code
     * topK} comes from multi-hop config, not the parent's verdict, so the inner-retriever log line
     * says {@code src=multihop-sub} rather than misreporting {@code router}/{@code explicit}.
     */
    public static final String SRC_MULTIHOP_SUB = "multihop-sub";

    /**
     * The standalone query a multi-turn follow-up was condensed to (set by {@code RagPromptBuilder}
     * when the contextualizer rewrote it). Present → retrieval/classification run on THIS query
     * while the prompt's user message stays the verbatim follow-up — so chat memory stores what the
     * user actually typed, but retrieval is still history-resolved. Read by {@code
     * PreRetrievalClassificationAdvisor} (planner input) and the RAA query transformer (single-hop
     * retrieval); absent → both use the verbatim user message unchanged.
     */
    public static final String CTX_RETRIEVAL_QUERY = "routing.retrievalQuery";
}
