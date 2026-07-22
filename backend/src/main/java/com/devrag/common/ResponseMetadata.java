package com.devrag.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.jspecify.annotations.Nullable;

public record ResponseMetadata(
        String model,
        int chunksRetrieved,
        long retrievalMs,
        long llmMs,
        // LLM token usage for this call (0 when the provider returned none). Surfaced for client
        // token visibility and read by the eval harness for the cost/latency probe (ADR-018).
        int inputTokens,
        int outputTokens,
        String quarkusRef,
        List<String> warnings,
        // Day-6: present only when multi-hop fan-out ran for this request; omitted from JSON
        // otherwise so atomic/bypass responses don't carry an empty block.
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable MultihopMetadata multihop,
        // The standalone query a multi-turn follow-up was condensed to before retrieval, or null
        // when nothing was rewritten (first turn / session-less / already standalone). Surfaced so
        // a
        // client can show "Interpreted as …"; omitted from JSON when null.
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String interpretedQuery,
        // A display label for a drama speaker/act/scene filter inferred from the query (e.g.
        // "HAMLET"), or null when none was inferred / an explicit filter was supplied. Surfaced so
        // the client can show a "Searching …'s speeches" chip; omitted from JSON when null.
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String inferredFilter,
        // The distinct corpora the router searched this turn in "auto" mode (e.g. ["quarkus",
        // "drama"]), surfaced as the "Sources" chip; absent/empty for an explicit corpus.
        @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable List<String> usedCorpora) {}
