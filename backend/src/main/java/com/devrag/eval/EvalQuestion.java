package com.devrag.eval;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One golden-set entry (ADR-018). Field names match the {@code questions.yaml} keys, so Jackson 3
 * record deserialization needs no {@code @JsonProperty}. {@code goldenSourceIds} (expected {@code
 * file_path} values) is required and non-empty; {@code goldenAnswer} is {@code null} when absent —
 * present on ~8 questions, for the Day-10 faithfulness / relevance evaluators only.
 */
public record EvalQuestion(
        String question, List<String> goldenSourceIds, @Nullable String goldenAnswer) {}
