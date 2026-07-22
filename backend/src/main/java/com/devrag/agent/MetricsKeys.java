package com.devrag.agent;

/**
 * Public {@code metrics.*} advisor-context keys. In the named-interface package so both the {@code
 * internal} retriever (writer) and {@link RagService} (reader) can reference it — same placement as
 * {@link RoutingKeys}.
 *
 * <p>Not registered with {@code ContextRegistry}: it's read post-chain off {@code
 * ChatClientResponse.context()} only to derive {@code llmMs}, never surfaced in MDC. The context
 * map propagates it regardless (RAA preserves {@code Query.context()} onto the response).
 */
public final class MetricsKeys {

    private MetricsKeys() {}

    /**
     * Per-request retrieval wall-clock in milliseconds ({@code Long}). The {@code @Primary}
     * retriever writes it into {@code Query.context()}; {@link RagService} reads it back to split
     * {@code llmMs = totalMs - retrievalMs}.
     */
    public static final String RETRIEVAL_MS = "metrics.retrievalMs";
}
