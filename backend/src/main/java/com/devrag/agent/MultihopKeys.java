package com.devrag.agent;

/**
 * Public {@code multihop.*} advisor-context / MDC keys. In the named-interface package (not {@code
 * .internal}) so {@code DevRagApplication} can register them for Reactor propagation without
 * piercing the module boundary — same reason as {@link RoutingKeys} (ADR-013 D13.3).
 */
public final class MultihopKeys {

    private MultihopKeys() {}

    /**
     * {@code true} iff fan-out should run: config-enabled AND decomposer produced &gt;1 sub-query.
     */
    public static final String CTX_ENABLED = "multihop.enabled";

    /** The resolved sub-queries ({@code List<String>}). */
    public static final String CTX_SUB_QUERIES = "multihop.subQueries";

    /** Number of sub-queries ({@code Integer}). */
    public static final String CTX_SUB_QUERY_COUNT = "multihop.subQueryCount";

    /** Total documents retrieved across all sub-queries before RRF fusion ({@code Integer}). */
    public static final String CTX_PRE_FUSION_COUNT = "multihop.preFusionCount";

    /** Documents remaining after fusion + dedupe + cap ({@code Integer}). */
    public static final String CTX_POST_FUSION_COUNT = "multihop.postFusionCount";
}
