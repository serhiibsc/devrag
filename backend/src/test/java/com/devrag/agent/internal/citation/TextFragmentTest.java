package com.devrag.agent.internal.citation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TextFragmentTest {

    @Test
    void shortOverlap_encodedAsSingleTextStart() {
        // 8 shared words (≤ the inline cap) → one contiguous text term, no comma.
        var answer = "The CORS filter rejects requests from untrusted origins.";
        var chunk =
                "Quarkus CORS support: the CORS filter rejects requests from untrusted origins before"
                        + " they reach your endpoint.";

        var directive = TextFragment.directive(answer, chunk);

        assertThat(directive)
                .isNotNull()
                .startsWith(":~:text=")
                .doesNotContain(",")
                .contains("CORS%20filter%20rejects")
                .contains("untrusted%20origins");
    }

    @Test
    void longOverlap_encodedAsStartCommaEnd() {
        var span =
                "Othello is a Moorish general in the service of the Venetian state who commands the"
                        + " defence of Cyprus against the Turkish fleet";
        var answer = "In the play, " + span + ".";
        var chunk = "Dramatis personae. " + span + ", and he is newly married to Desdemona.";

        var directive = TextFragment.directive(answer, chunk);

        // Long run → first few + last few words; the only literal comma is the start,end separator.
        assertThat(directive)
                .isNotNull()
                .startsWith(":~:text=")
                .contains("Othello%20is%20a%20Moorish")
                .contains("the%20Turkish%20fleet");
        assertThat(directive.chars().filter(c -> c == ',').count()).isEqualTo(1);
    }

    @Test
    void belowWordThreshold_returnsNull() {
        // Only "the vector store" overlaps — 3 words, under the 4-word floor.
        var answer = "Embeddings live in the vector store somewhere.";
        var chunk = "The vector store is Qdrant in this project.";

        assertThat(TextFragment.directive(answer, chunk)).isNull();
    }

    @Test
    void noOverlap_returnsNull() {
        assertThat(
                        TextFragment.directive(
                                "completely unrelated prose here",
                                "totally different words entirely"))
                .isNull();
    }

    @Test
    void inlineCitationMarkers_strippedBeforeMatching() {
        // The [1]/[2] markers sit inside the quoted run; stripping them keeps the run contiguous.
        var answer =
                "Quarkus uses a deterministic point id [1] computed from the file path [2] and index.";
        var chunk =
                "Ingestion stamps a deterministic point id computed from the file path and index so"
                        + " re-runs are idempotent.";

        assertThat(TextFragment.directive(answer, chunk))
                .isNotNull()
                .contains("deterministic%20point%20id")
                .contains("file%20path");
    }

    @Test
    void matchIsCaseAndPunctuationInsensitive_butPhraseIsVerbatim() {
        var answer = "it explains that virtual threads, not webflux, carry the streaming path";
        var chunk =
                "Servlet stack only: Virtual threads, not WebFlux, carry the streaming path here.";

        // Verbatim casing from the chunk is preserved in the emitted phrase.
        assertThat(TextFragment.directive(answer, chunk))
                .isNotNull()
                .contains("Virtual%20threads")
                .contains("WebFlux");
    }

    @Test
    void encodesReservedDelimiterCharacters() {
        // A hyphen and comma inside the run must be percent-encoded so they aren't read as
        // text-directive delimiters.
        var span = "the multi-hop retrieval, fusion, and re-ranking pipeline runs per query";
        var answer = "Here " + span + " end.";
        var chunk = "Design note: " + span + " before synthesis.";

        var directive = TextFragment.directive(answer, chunk);

        assertThat(directive).isNotNull().contains("multi%2Dhop").contains("%2C");
        // A literal comma only ever appears as the start,end separator — interior commas are
        // encoded.
        assertThat(directive.chars().filter(c -> c == ',').count()).isLessThanOrEqualTo(1);
    }

    @Test
    void emptyInputs_returnNull() {
        assertThat(TextFragment.directive("", "some chunk text here")).isNull();
        assertThat(TextFragment.directive("some answer text here", "")).isNull();
    }
}
