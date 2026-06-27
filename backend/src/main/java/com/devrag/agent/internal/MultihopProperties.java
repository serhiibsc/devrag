package com.devrag.agent.internal;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code app.rag.multihop.*} tuning (ADR-014). {@code enabled=false} = exact Day-5 behavior; {@code
 * perSubTopK} is per-sub-query, not inherited from the router's verdict (D6.4).
 */
@Validated
@ConfigurationProperties("app.rag.multihop")
public record MultihopProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("5") @Min(1) int perSubTopK,
        @DefaultValue("10") @Min(1) int postFusionCap,
        @DefaultValue("60") @Min(1) int rrfK,
        @DefaultValue("4") @Min(1) int maxSubQueries) {}
