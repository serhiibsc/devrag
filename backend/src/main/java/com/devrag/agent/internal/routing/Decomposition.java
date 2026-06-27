package com.devrag.agent.internal.routing;

import java.util.List;

/**
 * Structured output from {@link QueryDecomposer}: sub-queries + a one-line {@code rationale} for
 * log triage. Compact constructor normalises so callers never null-check (null/empty {@code
 * subQueries} → empty immutable list, which the service treats as a degenerate result and falls
 * back).
 */
public record Decomposition(List<String> subQueries, String rationale) {

    public Decomposition {
        subQueries = subQueries == null ? List.of() : List.copyOf(subQueries);
        if (rationale == null) {
            rationale = "";
        }
    }
}
