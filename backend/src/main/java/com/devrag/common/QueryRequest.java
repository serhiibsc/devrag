package com.devrag.common;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.jspecify.annotations.Nullable;

/**
 * Query payload. {@code sessionId} is REST-only: the controller resolves it from the {@code
 * X-Session-Id} header (not the JSON body) and it drives {@code MessageChatMemoryAdvisor} (ADR-015
 * D7.7). MCP tools leave it null — tools are stateless (invariant #1).
 *
 * <p>{@code minScore} optionally overrides the configured similarity threshold for this request
 * (REST body only, validated to {@code [0.0, 1.0]}); when null the retriever uses {@code
 * app.rag.similarity-threshold}. MCP tools leave it null and always use the default.
 *
 * <p>{@code corpus} selects which corpus to search ({@link CorpusIds}); null → the default
 * (Quarkus), {@code "auto"} → the corpus router picks (ADR-017). {@code filter} narrows a drama
 * query by character/act/scene (Qdrant payload filter); null → unfiltered.
 */
public record QueryRequest(
        @NotBlank String query,
        @Nullable @Min(1) @Max(50) Integer topK,
        @Nullable @DecimalMin("0.0") @DecimalMax("1.0") Double minScore,
        @Nullable String sessionId,
        @Nullable String corpus,
        @Valid @Nullable DramaFilter filter) {

    /** Body-only constructor (MCP tools, tests); everything past topK defaults to null. */
    public QueryRequest(String query, @Nullable Integer topK) {
        this(query, topK, null, null, null, null);
    }

    public QueryRequest withSessionId(@Nullable String sessionId) {
        return new QueryRequest(query, topK, minScore, sessionId, corpus, filter);
    }

    public QueryRequest withCorpus(@Nullable String corpus) {
        return new QueryRequest(query, topK, minScore, sessionId, corpus, filter);
    }
}
