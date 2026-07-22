package com.devrag.agent.internal.citation;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.devrag.agent.RagRetrievalProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;

class CitationHydratorTest {

    private final CitationHydrator hydrator =
            new CitationHydrator(new RagRetrievalProperties(5, 0.5, 200));

    /** Index-mapping tests don't exercise the text fragment; an empty answer never overlaps. */
    private static final String NO_ANSWER = "";

    private static Document doc(int i) {
        return Document.builder()
                .id("id-" + i)
                .text("Text of chunk " + i)
                .metadata(
                        Map.of(
                                "title",
                                "Title " + i,
                                "file_path",
                                "file" + i + ".adoc",
                                "source",
                                "https://github.com/quarkusio/quarkus/blob/3.36.0/file"
                                        + i
                                        + ".adoc"))
                .score(0.8 + i * 0.01)
                .build();
    }

    @Test
    void happyPath_allIndicesInRange() {
        var docs = List.of(doc(0), doc(1), doc(2));
        // 1-based: index n maps to docs.get(n - 1).
        var citations = hydrator.hydrate(List.of(1, 2, 3), docs, NO_ANSWER);

        assertThat(citations).hasSize(3);
        assertThat(citations.get(0).id()).isEqualTo(1);
        assertThat(citations.get(0).title()).isEqualTo("Title 0");
        assertThat(citations.get(1).id()).isEqualTo(2);
        assertThat(citations.get(2).id()).isEqualTo(3);
    }

    @Test
    void outOfRangeIndex_droppedWithWarn() {
        var docs = List.of(doc(0), doc(1), doc(2));
        // 2 is valid (→ docs.get(1)); 5 exceeds the 1-based upper bound and is dropped.
        var citations = hydrator.hydrate(List.of(2, 5), docs, NO_ANSWER);

        assertThat(citations).hasSize(1);
        assertThat(citations.get(0).id()).isEqualTo(2);
        assertThat(citations.get(0).title()).isEqualTo("Title 1");
    }

    @Test
    void bothIndicesOutOfRange_droppedWithTwoWarns() {
        var logger = (Logger) LoggerFactory.getLogger(CitationHydrator.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var docs = List.of(doc(0), doc(1), doc(2));
            // 0 is below the new 1-based lower bound; 5 is above the upper bound — both rejected.
            var citations = hydrator.hydrate(List.of(0, 5), docs, NO_ANSWER);

            assertThat(citations).isEmpty();
            long warns = appender.list.stream().filter(e -> e.getLevel() == Level.WARN).count();
            assertThat(warns).isEqualTo(2);
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void emptyIndices_returnsEmpty() {
        var docs = List.of(doc(0));
        var citations = hydrator.hydrate(List.of(), docs, NO_ANSWER);
        assertThat(citations).isEmpty();
    }

    @Test
    void nullIndices_returnsEmpty() {
        var docs = List.of(doc(0));
        var citations = hydrator.hydrate(null, docs, NO_ANSWER);
        assertThat(citations).isEmpty();
    }

    @Test
    void duplicateIndices_deduped() {
        var docs = List.of(doc(0), doc(1));
        var citations = hydrator.hydrate(List.of(1, 1, 2, 1), docs, NO_ANSWER);

        assertThat(citations).hasSize(2);
        assertThat(citations.stream().map(c -> c.id()).distinct().count()).isEqualTo(2);
    }

    @Test
    void snippet_truncatesAt200Chars() {
        var longText = "A".repeat(300);
        var docs =
                List.of(
                        Document.builder()
                                .id("id-0")
                                .text(longText)
                                .metadata(Map.of())
                                .score(0.9)
                                .build());
        var citations = hydrator.hydrate(List.of(1), docs, NO_ANSWER);

        assertThat(citations.get(0).snippet()).hasSize(200 + "… (truncated)".length()); // = 213
        assertThat(citations.get(0).snippet()).endsWith("… (truncated)");
    }

    @Test
    void textFragmentAppended_whenAnswerQuotesChunk() {
        var doc =
                Document.builder()
                        .id("id-0")
                        .text(
                                "Quarkus CORS support: the CORS filter rejects requests from"
                                        + " untrusted origins before reaching your endpoint.")
                        .metadata(
                                Map.of(
                                        "source",
                                        "https://github.com/quarkusio/quarkus/blob/3.36.0/cors.adoc"))
                        .score(0.9)
                        .build();
        var answer = "The CORS filter rejects requests from untrusted origins [1].";

        var citations = hydrator.hydrate(List.of(1), List.of(doc), answer);

        // No existing '#': one is introduced before the directive.
        assertThat(citations.get(0).url())
                .startsWith("https://github.com/quarkusio/quarkus/blob/3.36.0/cors.adoc#:~:text=")
                .contains("CORS%20filter%20rejects");
    }

    @Test
    void textFragmentReplacesExistingAnchor_singleScrollTarget() {
        var doc =
                Document.builder()
                        .id("id-0")
                        .text("Othello is a Moorish general in the service of the Venetian state.")
                        .metadata(
                                Map.of(
                                        "source",
                                        "https://www.folger.edu/explore/othello/read/1/3/#line-1.3.56"))
                        .score(0.9)
                        .build();
        var answer = "Othello is a Moorish general in the service of the Venetian state.";

        var citations = hydrator.hydrate(List.of(1), List.of(doc), answer);

        // The stored element anchor is DROPPED when a fragment exists — anchor + fragment are two
        // competing scroll targets and make the page hop. One '#', fragment only.
        var url = citations.get(0).url();
        assertThat(url)
                .startsWith("https://www.folger.edu/explore/othello/read/1/3/#:~:text=")
                .doesNotContain("#line-1.3.56");
        assertThat(url.chars().filter(c -> c == '#').count()).isEqualTo(1);
    }

    @Test
    void urlUnchanged_whenAnswerDoesNotOverlapChunk() {
        var doc =
                Document.builder()
                        .id("id-0")
                        .text("Quarkus CORS configuration reference and examples.")
                        .metadata(
                                Map.of("source", "https://github.com/quarkusio/quarkus/cors.adoc"))
                        .score(0.9)
                        .build();

        var citations =
                hydrator.hydrate(List.of(1), List.of(doc), "Completely unrelated answer prose.");

        assertThat(citations.get(0).url())
                .isEqualTo("https://github.com/quarkusio/quarkus/cors.adoc");
        assertThat(citations.get(0).contextUrl()).isNull();
    }

    @Test
    void drama_lineAccurate_exactMatchAnchorsToQuotedLine() {
        // "xxxxx " (6 chars) pads so "A dagger…" begins at offset 6; line_index maps offset 0→line
        // 2.1.42 (speech head) and offset 6→line 2.1.50 (where the quote sits).
        var doc =
                Document.builder()
                        .id("id-0")
                        .text("xxxxx A dagger of the mind, a false creation.")
                        .metadata(
                                Map.of(
                                        "source",
                                        "https://www.folger.edu/explore/macbeth/read/2/1/#line-2.1.42",
                                        "ftln_start",
                                        594,
                                        "line_index",
                                        "0:2.1.42;6:2.1.50",
                                        "chunk_index",
                                        0))
                        .score(0.9)
                        .build();
        var answer = "He sees a dagger of the mind, a false creation [1].";

        var c = hydrator.hydrate(List.of(1), List.of(doc), answer).get(0);

        // "Exact match": native anchor to the QUOTED line (2.1.50), resolved via line_index — NOT
        // the
        // speech head (2.1.42).
        assertThat(c.url())
                .isEqualTo("https://www.folger.edu/explore/macbeth/read/2/1/#line-2.1.50");
        // "Speech start": the stored speech-head anchor.
        assertThat(c.contextUrl())
                .isEqualTo("https://www.folger.edu/explore/macbeth/read/2/1/#line-2.1.42");
        assertThat(c.ftln()).isEqualTo(594);
    }

    @Test
    void drama_overlapButNoLineIndex_fallsBackToSpeechAnchor() {
        // A quote overlap exists, but the chunk carries no line_index (older data / a later chunk)
        // →
        // the single speech-head anchor, no exact-line link.
        var doc =
                Document.builder()
                        .id("id-0")
                        .text("A dagger of the mind, a false creation.")
                        .metadata(
                                Map.of(
                                        "source",
                                        "https://www.folger.edu/explore/macbeth/read/2/1/#line-2.1.42",
                                        "ftln_start",
                                        594))
                        .score(0.9)
                        .build();
        var answer = "It is a dagger of the mind, a false creation [1].";

        var c = hydrator.hydrate(List.of(1), List.of(doc), answer).get(0);

        assertThat(c.url())
                .isEqualTo("https://www.folger.edu/explore/macbeth/read/2/1/#line-2.1.42");
        assertThat(c.contextUrl()).isNull();
    }

    @Test
    void drama_noOverlap_keepsSpeechAnchorOnly_noContextUrl() {
        var doc =
                Document.builder()
                        .id("id-0")
                        .text("A speech the answer paraphrases without quoting verbatim.")
                        .metadata(
                                Map.of(
                                        "source",
                                        "https://www.folger.edu/explore/macbeth/read/2/1/#line-2.1.42",
                                        "ftln_start",
                                        594))
                        .score(0.9)
                        .build();

        var c = hydrator.hydrate(List.of(1), List.of(doc), "Entirely unrelated prose.").get(0);

        // No phrase overlap → the single speech-start anchor, no separate context link.
        assertThat(c.url())
                .isEqualTo("https://www.folger.edu/explore/macbeth/read/2/1/#line-2.1.42");
        assertThat(c.contextUrl()).isNull();
        assertThat(c.ftln()).isEqualTo(594);
    }

    @Test
    void drama_title_humanizesActScene() {
        var doc =
                Document.builder()
                        .id("id-0")
                        .text("A Polonius speech.")
                        .metadata(
                                Map.of(
                                        "title",
                                        "Hamlet — Polonius (1.3)",
                                        "source",
                                        "https://www.folger.edu/explore/hamlet/read/1/3/#line-1.3.60",
                                        "ftln_start",
                                        531))
                        .score(0.9)
                        .build();

        var c = hydrator.hydrate(List.of(1), List.of(doc), "unrelated prose").get(0);

        assertThat(c.title()).isEqualTo("Hamlet — Polonius (Act 1, Scene 3)");
    }

    @Test
    void quarkus_multiLineCodeOverlap_keepsSectionAnchor_noFragment() {
        // A multi-line code overlap (the rendered chunk keeps its <pre> newlines): the fragment's
        // cross-line terms hop on GitHub's blob, so it's dropped and the #section anchor survives.
        var doc =
                Document.builder()
                        .id("id-0")
                        .text(
                                "Configure CORS\n"
                                        + "package org.acme.http.security;\n\n"
                                        + "import io.quarkus.vertx.http.security.HttpSecurity;\n"
                                        + "import jakarta.enterprise.event.Observes;")
                        .metadata(
                                Map.of(
                                        "source",
                                        "https://github.com/quarkusio/quarkus/blob/3.36.0/security-cors.adoc#configure-cors"))
                        .score(0.9)
                        .build();
        var answer =
                "Add import io.quarkus.vertx.http.security.HttpSecurity;"
                        + " import jakarta.enterprise.event.Observes; to the top [1].";

        var url = hydrator.hydrate(List.of(1), List.of(doc), answer).get(0).url();

        assertThat(url)
                .isEqualTo(
                        "https://github.com/quarkusio/quarkus/blob/3.36.0/security-cors.adoc#configure-cors")
                .doesNotContain(":~:text=");
    }

    @Test
    void quarkus_singleLineCodeOverlap_getsFragment() {
        // A single code line has no cross-line term to hop on, so the fragment is kept — code can
        // still win a clean scroll.
        var doc =
                Document.builder()
                        .id("id-0")
                        .text(
                                "Configure CORS\n"
                                        + "httpSecurity.cors(\"https://example.com\"); // allow the example origin only")
                        .metadata(
                                Map.of(
                                        "source",
                                        "https://github.com/quarkusio/quarkus/blob/3.36.0/security-cors.adoc#configure-cors"))
                        .score(0.9)
                        .build();
        var answer = "Set it so it will allow the example origin only [1].";

        var url = hydrator.hydrate(List.of(1), List.of(doc), answer).get(0).url();

        assertThat(url)
                .startsWith(
                        "https://github.com/quarkusio/quarkus/blob/3.36.0/security-cors.adoc#:~:text=")
                .contains("allow%20the%20example%20origin%20only");
    }
}
