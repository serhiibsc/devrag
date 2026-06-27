package com.devrag.agent.internal.citation;

import java.util.List;

/**
 * Structured response from the LLM. Public so RagService (in parent package) can reference it;
 * Modulith's agent.internal sub-package prevents other modules from using it.
 *
 * <p>Fields are normalized to non-null: a null {@code answer} becomes empty, and null {@code
 * citedSourceIndices} becomes an empty list so callers never null-check.
 */
public record LlmRagAnswer(String answer, List<Integer> citedSourceIndices) {

    public LlmRagAnswer {
        answer = answer == null ? "" : answer;
        citedSourceIndices =
                citedSourceIndices == null ? List.of() : List.copyOf(citedSourceIndices);
    }
}
