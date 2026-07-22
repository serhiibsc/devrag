package com.devrag.eval;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One golden-set entry. Field names match the {@code questions.yaml} keys, so Jackson 3 record
 * deserialization needs no {@code @JsonProperty}. {@code goldenSourceIds} (expected {@code
 * file_path} values) is required and non-empty; {@code goldenAnswer} is present on ~8 questions,
 * for the faithfulness / relevance evaluators only.
 */
public record EvalQuestion(
        String question, List<String> goldenSourceIds, @Nullable String goldenAnswer) {}
