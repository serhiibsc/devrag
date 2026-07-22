package com.devrag.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * Guards against silent divergence between the sync ({@code rag-system.md}) and streaming ({@code
 * rag-system-streaming.md}) system prompts. The two files INTENTIONALLY differ in output format
 * (JSON envelope vs trailing {@code CITED:} line, ADR-015 D7.2), but they must share the same
 * grounding contract: answer only from the excerpts, the verbatim refusal-prefix sentence + the
 * scope-redirect rule, no invented URLs/keys, and 1-based citation indices. If someone edits one
 * prompt's grounding rules without the other, this test fails instead of the behavior drifting
 * unnoticed (mitigation for the two-prompt maintainability risk).
 */
class RagPromptConsistencyTest {

    private static final String SYNC_PROMPT = "prompts/rag-system.md";
    private static final String STREAMING_PROMPT = "prompts/rag-system-streaming.md";

    /** Grounding rules that must appear verbatim in BOTH prompts regardless of output format. */
    private static final String[] SHARED_GROUNDING_RULES = {
        "ONLY information from the documentation excerpts",
        "a different subject or product than the one asked about",
        "MUST START with exactly this sentence: `The provided sources do not cover this topic.`",
        "MUST add one or two short sentences that redirect the user",
        "grounded ONLY in {corpusScope}",
        "name ONLY {corpusScope}, and never mention any other corpus",
        "Tailor it to the actual question",
        "must not answer the question, add any fact from memory",
        "claim {corpusScope} covers a subject it does not",
        "Never invent URLs, class names, configuration keys",
        "1-based index in square brackets",
    };

    @Test
    void bothPromptsShareTheGroundingContract() {
        var sync = read(SYNC_PROMPT);
        var streaming = read(STREAMING_PROMPT);

        for (var rule : SHARED_GROUNDING_RULES) {
            assertThat(sync).as("sync prompt must contain grounding rule: %s", rule).contains(rule);
            assertThat(streaming)
                    .as("streaming prompt must contain grounding rule: %s", rule)
                    .contains(rule);
        }
    }

    @Test
    void outputFormatsStayDistinct() {
        // The formats must NOT converge: sync uses a JSON envelope placeholder; streaming uses the
        // trailing CITED: line and explicitly forbids JSON.
        assertThat(read(SYNC_PROMPT)).contains("{format}");
        assertThat(read(STREAMING_PROMPT)).contains("CITED:").doesNotContain("{format}");
    }

    private static String read(String path) {
        try {
            return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load prompt resource: " + path, e);
        }
    }
}
