package com.devrag.agent.internal.routing;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Query-routing config: the broad-vs-specific {@code app.rag.router.*} and corpus {@code
 * app.rag.corpus-router.*} knobs. Shares the {@code app.rag} prefix with {@code
 * RagRetrievalProperties} — legal, since the leaf keys don't collide.
 */
@Validated
@ConfigurationProperties("app.rag")
public record RoutingProperties(
        @DefaultValue Router router, @DefaultValue CorpusRouter corpusRouter) {

    public record Router(@DefaultValue("true") boolean enabled, @DefaultValue TopK topK) {}

    public record TopK(
            @DefaultValue("10") @Min(1) int broad, @DefaultValue("3") @Min(1) int specific) {}

    /** {@code app.rag.corpus-router.*} — distinct from the {@code CorpusRouter} classifier bean. */
    public record CorpusRouter(@DefaultValue("true") boolean enabled) {}
}
