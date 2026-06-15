package com.devrag.agent;

/**
 * Public {@code metrics.*} advisor-context keys (ADR-018, query-path timers). Lives in the
 * named-interface package so both the {@code internal} retriever (writer) and {@link RagService}
 * (reader) can reference it without piercing the module boundary — same placement rationale as
 * {@link RoutingKeys} / {@link MultihopKeys}.
 *
 * <p>Unlike the {@code routing.*}/{@code multihop.*} scalars, this is <em>not</em> registered with
 * {@code ContextRegistry} in {@code DevRagApplication}: it is read post-chain off {@code
 * ChatClientResponse.context()} purely to derive {@code llmMs}, and never needs to surface in the
 * MDC dev-log bracket. The advisor context map propagates it regardless of registration (RAA
 * preserves the {@code Query.context()} onto the response, same as the multi-hop fusion counts).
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
