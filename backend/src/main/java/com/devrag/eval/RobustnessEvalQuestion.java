package com.devrag.eval;

import org.jspecify.annotations.Nullable;

/**
 * One behavioural-robustness eval case: a question, the CORPUS to search, and the EXPECTED
 * behaviour — {@code "answer"} (a grounded, cited answer) or {@code "refuse"} (exactly the refusal
 * string, no citations). {@code note} documents why the case exists (e.g. a false-premise question
 * that must answer the real part without inventing the false one). {@code optional} marks a ceiling
 * case (outcome / specific-scene / semantic-recall over archaic verse): still run and reported, but
 * a miss does NOT fail the gate — those need bigger levers (hybrid BM25, a play-scope filter), not
 * a pretend-pass.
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
