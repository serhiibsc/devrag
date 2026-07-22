package com.devrag.eval;

import org.jspecify.annotations.Nullable;

/**
 * One behavioural-robustness case: a question, the CORPUS to search, and the EXPECTED behaviour —
 * {@code "answer"} (grounded + cited) or {@code "refuse"} (exactly the refusal string). {@code
 * note} documents why the case exists. {@code optional} marks a ceiling case (still run and
 * reported, but a miss doesn't fail the gate — those need bigger levers, not a pretend-pass).
 */
public record RobustnessEvalQuestion(
        String question,
        String corpus,
        String expect,
        @Nullable String note,
        @Nullable Boolean optional) {

    boolean isOptional() {
        return Boolean.TRUE.equals(optional);
    }
}
