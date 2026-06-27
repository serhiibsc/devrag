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
        var citations = hydrator.hydrate(List.of(1, 2, 3), docs);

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
        var citations = hydrator.hydrate(List.of(2, 5), docs);

        assertThat(citations).hasSize(1);
        assertThat(citations.get(0).id()).isEqualTo(2);
        assertThat(citations.get(0).title()).isEqualTo("Title 1");
    }

    @Test
    void bothIndicesOutOfRange_droppedWithTwoWarns() {
        Logger logger = (Logger) LoggerFactory.getLogger(CitationHydrator.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            var docs = List.of(doc(0), doc(1), doc(2));
            // 0 is below the new 1-based lower bound; 5 is above the upper bound — both rejected.
            var citations = hydrator.hydrate(List.of(0, 5), docs);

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
        var citations = hydrator.hydrate(List.of(), docs);
        assertThat(citations).isEmpty();
    }

    @Test
    void nullIndices_returnsEmpty() {
        var docs = List.of(doc(0));
        var citations = hydrator.hydrate(null, docs);
        assertThat(citations).isEmpty();
    }

    @Test
    void duplicateIndices_deduped() {
        var docs = List.of(doc(0), doc(1));
        var citations = hydrator.hydrate(List.of(1, 1, 2, 1), docs);

        assertThat(citations).hasSize(2);
        assertThat(citations.stream().map(c -> c.id()).distinct().count()).isEqualTo(2);
    }

    @Test
    void snippet_truncatesAt200Chars() {
        String longText = "A".repeat(300);
        var docs =
                List.of(
                        Document.builder()
                                .id("id-0")
                                .text(longText)
                                .metadata(Map.of())
                                .score(0.9)
                                .build());
        var citations = hydrator.hydrate(List.of(1), docs);

        assertThat(citations.get(0).snippet()).hasSize(215); // 200 + "... (truncated)"
        assertThat(citations.get(0).snippet()).endsWith("... (truncated)");
    }
}
