package com.devrag.agent;

/**
 * Micrometer metric names for the query path (ADR-018). Centralized so each timer/summary
 * identifier is defined once rather than repeated as a string literal across {@link RagService} and
 * the {@code internal} retriever. Same named-interface placement rationale as {@link MetricsKeys}:
 * both {@code agent} and {@code agent.internal} reference it without piercing the module boundary.
 */
public final class MetricNames {

    private MetricNames() {}

    /** Full per-request retrieval wall-clock timer (written by the {@code @Primary} retriever). */
    public static final String RETRIEVAL = "devrag.rag.retrieval";

    /** End-to-end advised-call timer (retrieval + LLM). */
    public static final String TOTAL = "devrag.rag.total";

    /** LLM-only timer ({@code total - retrieval}). */
    public static final String LLM = "devrag.rag.llm";

    /** Prompt/completion token-count distribution summary (tagged {@code type=input|output}). */
    public static final String TOKENS = "devrag.rag.tokens";
}
