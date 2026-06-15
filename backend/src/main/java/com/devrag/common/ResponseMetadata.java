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
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable MultihopMetadata multihop) {}
