package com.devrag.common;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.jspecify.annotations.Nullable;

/**
 * Query payload. {@code sessionId} is REST-only: the controller resolves it from the {@code
 * X-Session-Id} header (not the JSON body) and it drives {@code MessageChatMemoryAdvisor} (ADR-015
 * D7.7). MCP tools leave it null — tools are stateless (invariant #1).
 */
public record QueryRequest(
        @NotBlank String query,
        @Nullable @Min(1) @Max(50) Integer topK,
        @Nullable String sessionId) {

    /** Body-only constructor (MCP tools, tests); sessionId defaults to null. */
    public QueryRequest(String query, @Nullable Integer topK) {
        this(query, topK, null);
    }

    public QueryRequest withSessionId(@Nullable String sessionId) {
        return new QueryRequest(query, topK, sessionId);
    }
}
