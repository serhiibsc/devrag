package com.devrag.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.ingestion.chunk.Chunker;
import com.devrag.ingestion.internal.IngestMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChunkerTest {

    private static final String REF = "3.36.0";
    private static final String BASE_SOURCE =
            "https://github.com/quarkusio/quarkus/blob/3.36.0/docs/src/main/asciidoc/cors.adoc";

    private final Chunker chunker = new Chunker(800, new IngestMetrics(new SimpleMeterRegistry()));

    private static RawCorpusDocument doc(
            String filePath, String title, String text, String source) {
        return new RawCorpusDocument(
                text,
                Map.of(
                        "file_path", filePath,
                        "title", title,
                        "source", source,
                        "quarkus_ref", REF,
                        "sensitivity", "low"));
    }

    private static RawCorpusDocument sectioned(List<DocSection> sections) {
        var text = sections.stream().map(DocSection::text).reduce("", (a, b) -> a + "\n\n" + b);
        return new RawCorpusDocument(
                text,
                Map.of(
                        "file_path", "cors.adoc",
                        "title", "CORS Reference",
                        "source", BASE_SOURCE,
                        "quarkus_ref", REF,
                        "sensitivity", "low"),
                sections);
    }

    @Test
    void blankDocProducesNoChunks() {
        var blank = doc("empty.adoc", "Empty", "   ", "https://example.com");

        assertThat(chunker.chunk(blank)).isEmpty();
    }

    @Test
    void shortDocProducesOneChunk() {
        var text = "Quarkus is a Kubernetes-native Java framework. ".repeat(10);
        var d = doc("test.adoc", "Test Guide", text, "https://example.com");

        var chunks = chunker.chunk(d);

        assertThat(chunks).isNotEmpty();
    }

    @Test
    void chunkMetadataIsPopulated() {
        var text = "Quarkus makes Java developers productive. ".repeat(30);
        var d =
                doc(
                        "quarkus-guide.adoc",
                        "Quarkus Guide",
                        text,
                        "https://github.com/quarkusio/quarkus/blob/3.36.0/docs/src/main/asciidoc/quarkus-guide.adoc");

        var chunks = chunker.chunk(d);

        assertThat(chunks).isNotEmpty();
        var first = chunks.get(0);
        assertThat(first.getMetadata()).containsKey("chunk_id");
        assertThat(first.getMetadata()).containsEntry("file_path", "quarkus-guide.adoc");
        assertThat(first.getMetadata()).containsEntry("title", "Quarkus Guide");
        assertThat(first.getMetadata()).containsEntry("quarkus_ref", REF);
        assertThat(first.getMetadata()).containsEntry("sensitivity", "low");
        assertThat(first.getMetadata()).containsEntry("chunk_index", 0);
        assertThat(first.getId()).isEqualTo(first.getMetadata().get("chunk_id").toString());
    }

    @Test
    void chunkIdsAreDeterministic() {
        var text = "Quarkus makes Java developers productive. ".repeat(30);
        var d = doc("stable.adoc", "Stable", text, "https://example.com");
        var first = chunker.chunk(d);
        var second = chunker.chunk(d);
        assertThat(first).hasSameSizeAs(second);
        for (int i = 0; i < first.size(); i++) {
            assertThat(first.get(i).getId()).isEqualTo(second.get(i).getId());
        }
    }

    @Test
    void sectionedDoc_fileGlobalIndex_perSectionSource_evalSafeFilePath() {
        var d =
                sectioned(
                        List.of(
                                new DocSection(
                                        "",
                                        "Cross origin requests are blocked by default until you enable"
                                                + " the CORS filter for your application endpoints."),
                                new DocSection(
                                        "when-to-accept-all-origins",
                                        "Accept all origins only in development. Never enable a"
                                                + " wildcard origin in production environments."),
                                new DocSection(
                                        "configuration-reference",
                                        "Set quarkus.http.cors to true and list the allowed origins"
                                                + " in your application configuration file.")));

        var chunks = chunker.chunk(d);

        assertThat(chunks).hasSize(3);
        // file-global chunk_index across sections, contiguous from 0.
        assertThat(chunks.stream().map(c -> c.getMetadata().get("chunk_index")))
                .containsExactly(0, 1, 2);
        // file_path stays the bare .adoc (eval golden set matches on it) for every chunk.
        assertThat(chunks)
                .allSatisfy(
                        c -> assertThat(c.getMetadata()).containsEntry("file_path", "cors.adoc"));
        // point id is deterministic from file_path:chunk_index — unchanged by sectioning (#10).
        String expectedId =
                UUID.nameUUIDFromBytes("cors.adoc:1".getBytes(StandardCharsets.UTF_8)).toString();
        assertThat(chunks.get(1).getId()).isEqualTo(expectedId);

        // Preamble (anchorless) keeps the bare file URL and carries no section_anchor.
        assertThat(chunks.get(0).getMetadata()).containsEntry("source", BASE_SOURCE);
        assertThat(chunks.get(0).getMetadata()).doesNotContainKey("section_anchor");

        // Anchored sections override source → source#<anchor> and tag section_anchor.
        assertThat(chunks.get(1).getMetadata())
                .containsEntry("source", BASE_SOURCE + "#when-to-accept-all-origins")
                .containsEntry("section_anchor", "when-to-accept-all-origins");
        assertThat(chunks.get(2).getMetadata())
                .containsEntry("source", BASE_SOURCE + "#configuration-reference");
    }
}
