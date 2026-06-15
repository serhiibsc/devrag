package com.devrag.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.ingestion.chunk.Chunker;
import com.devrag.ingestion.internal.IngestMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ChunkerTest {

    private static final String REF = "3.36.0";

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
}
