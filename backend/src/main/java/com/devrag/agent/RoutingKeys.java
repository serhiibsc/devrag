package com.devrag.agent;

/**
 * Public {@code routing.*} advisor-context / MDC keys. In the named-interface package (not {@code
 * .internal}) so {@code DevRagApplication} can register them for Reactor propagation without
 * piercing the module boundary.
 */
public final class RoutingKeys {

    private RoutingKeys() {}

    /**
     * The resolved single-hop {@code topK}. On the multi-hop path {@code MultiHopRetriever}
     * overrides each sub-query with {@code perSubTopK} instead (see {@link #SRC_MULTIHOP_SUB}), so
     * this applies only when the query wasn't decomposed.
     */
    public static final String CTX_TOP_K = "routing.topK";

    /**
     * Optional per-request similarity-threshold override (REST {@code minScore}); absent → the
     * configured default. Advisor-context only (not MDC), inherited by multi-hop sub-queries.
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
     * Stamped on each sub-query context by {@code MultiHopRetriever}, so the inner-retriever log
     * says {@code src=multihop-sub} rather than misreporting {@code router}/{@code explicit}.
     */
    public static final String SRC_MULTIHOP_SUB = "multihop-sub";

    /**
     * The standalone query a follow-up was condensed to (set by {@code RagPromptBuilder}). Present
     * → retrieval/classification run on it while the prompt keeps the verbatim message; absent →
     * both use the verbatim message.
     */
    public static final String CTX_RETRIEVAL_QUERY = "routing.retrievalQuery";
}
