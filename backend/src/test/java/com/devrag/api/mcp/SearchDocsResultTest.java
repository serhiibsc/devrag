package com.devrag.api.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.retrieval.RetrievedChunk;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@code search_docs} result shape. The drama citation anchors (play/character/ftln) must be
 * server-hydrated into the result: without them an MCP host concludes "FTLN isn't indexed" and
 * answers from its own memory — observed 2026-07-08 (host cited FTLN 529 "from external
 * scholarship"; the corpus's golden is 531).
 */
class SearchDocsResultTest {

    @Test
    void dramaChunkCarriesPlayCharacterAndFtln() {
        var chunk =
                new RetrievedChunk(
                        "8f14e45f-ceea-367a-9a36-dedd4bea2543",
                        "This above all: to thine own self be true",
                        Map.of(
                                "title", "Hamlet — Polonius (1.3)",
                                "source", "https://folger.example/ham#1.3",
                                "play", "Hamlet",
                                "character", "POLONIUS",
                                // Long, as the Qdrant payload read widens integers (both paths).
                                "ftln_start", 531L),
                        0.42);

        var result = BareMcpToolRegistrar.toResult(chunk, 200);

        assertThat(result)
                .containsEntry("title", "Hamlet — Polonius (1.3)")
                .containsEntry("url", "https://folger.example/ham#1.3")
                .containsEntry("play", "Hamlet")
                .containsEntry("character", "POLONIUS")
                .containsEntry("ftln", 531L)
                .containsEntry("chunk_id", "8f14e45f-ceea-367a-9a36-dedd4bea2543");
    }

    @Test
    void quarkusChunkOmitsDramaFields() {
        var chunk =
                new RetrievedChunk(
                        "id-1",
                        "Use quarkus.http.port to configure the HTTP port.",
                        Map.of("source", "https://quarkus.io/guides/http-reference"),
                        0.9);

        var result = BareMcpToolRegistrar.toResult(chunk, 200);

        assertThat(result)
                .containsEntry("title", "Quarkus Documentation")
                .doesNotContainKeys("play", "character", "ftln");
    }

    @Test
    void longTextIsTruncatedToSnippet() {
        var chunk = new RetrievedChunk("id-2", "x".repeat(300), Map.of(), 0.1);

        var result = BareMcpToolRegistrar.toResult(chunk, 200);

        assertThat((String) result.get("snippet")).hasSize(200 + "… (truncated)".length());
    }
}
