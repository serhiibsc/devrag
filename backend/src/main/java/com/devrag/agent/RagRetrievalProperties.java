package com.devrag.agent;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Shared {@code app.rag.*} retrieval tunables (#23), centralized so the agent retriever, citation
 * snippet, and the MCP {@code search_docs} tool bind them ONCE rather than each repeating
 * {@code @Value} / private-constant literals (which could silently drift). Lives in the agent
 * named-interface package so {@code api} may inject it too. Multi-hop tuning stays separate under
 * {@code app.rag.multihop} ({@code MultihopProperties}); unknown nested keys are ignored by
 * binding.
 */
@Validated
@ConfigurationProperties("app.rag")
public record RagRetrievalProperties(
        @DefaultValue("5") @Min(1) int topK,
        @DefaultValue("0.5") @DecimalMin("0.0") @DecimalMax("1.0") double similarityThreshold,
        @DefaultValue("200") @Min(1) int snippetMaxChars) {}
