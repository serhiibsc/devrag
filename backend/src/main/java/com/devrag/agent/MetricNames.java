package com.devrag.agent;

/**
 * Micrometer metric names for the query path. Centralized so each timer identifier is defined once
 * rather than repeated across {@link RagService} and the {@code internal} retriever.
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
