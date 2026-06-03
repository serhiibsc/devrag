package com.devrag.agent;

/**
 * Public {@code routing.*} advisor-context / MDC keys (ADR-013). In the named-interface package
 * (not {@code .internal}) so {@code DevRagApplication} can register them for Reactor propagation
 * without piercing the module boundary.
 */
public final class RoutingKeys {

    private RoutingKeys() {}

    /** The resolved {@code topK} the retriever should use. */
    public static final String CTX_TOP_K = "routing.topK";

    /** The classifier's label (when the router ran). */
    public static final String CTX_LABEL = "routing.label";

    /** Provenance of the topK decision: one of the {@code SRC_*} values below. */
    public static final String CTX_SOURCE = "routing.source";

    public static final String SRC_EXPLICIT = "explicit";
    public static final String SRC_ROUTER = "router";
    public static final String SRC_DEFAULT = "default";

    /**
     * Stamped on each per-sub-query context by {@code MultiQueryDocumentRetriever}: the sub-query's
     * {@code topK} comes from multi-hop config, not the parent's verdict, so the inner-retriever
     * log line says {@code src=multihop-sub} rather than misreporting {@code router}/{@code
     * explicit}.
     */
    public static final String SRC_MULTIHOP_SUB = "multihop-sub";
}
