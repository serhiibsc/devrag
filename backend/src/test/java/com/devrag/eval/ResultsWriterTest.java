package com.devrag.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class ResultsWriterTest {

    private static ReportMeta meta() {
        return new ReportMeta(
                "2026-06-07",
                "3.36.0",
                23,
                9,
                "claude-sonnet-4-6",
                "OpenAI text-embedding-3-small (1536d)",
                "Ollama all-minilm (384d)");
    }

    @Test
    void render_emitsHeaderTableAndRows() {
        // Pass-rates as raw fractions: ResultsWriter renders rate*100 at one decimal, so
        // 1.0→100.0, 8/9→88.9, 7/9→77.8, 6/9→66.7 — the assertions below pin that math.
        String md =
                ResultsWriter.render(
                        meta(),
                        List.of(
                                new CellResult(
                                        "bge-384", false, false, "3", 0.5, 0.7, 1.0, 8.0 / 9.0,
                                        7.0 / 9.0, 1800L, 1200.0, 180.0, 0.0063),
                                new CellResult(
                                        "oai-1536",
                                        true,
                                        true,
                                        "auto",
                                        0.8,
                                        0.9,
                                        8.0 / 9.0,
                                        1.0,
                                        6.0 / 9.0,
                                        2200L,
                                        1500.4,
                                        200.6,
                                        0.0090)));

        assertThat(md).contains("# DevRAG evaluation — results 2026-06-07");
        assertThat(md).contains("answer subset (Decision C)");
        assertThat(md).contains("24→12");
        // The three answer-quality columns are documented in the preamble.
        assertThat(md).contains("corr% = correctness");
        assertThat(md)
                .contains(
                        "| embedding | router | multihop | topK | Recall@K | MRR | faith% | rel% |"
                                + " corr% | p50 (ms) | in/out tok | $est |");
        // Rounded token means (180.0→180, 200.6→201, 1500.4→1500), 3-dp metrics, 4-dp cost,
        // 1-dp pass-rate percentages.
        assertThat(md)
                .contains(
                        "| bge-384 | off | off | 3 | 0.500 | 0.700 | 100.0 | 88.9 | 77.8 | 1800 |"
                                + " 1200/180 | 0.0063 |");
        assertThat(md)
                .contains(
                        "| oai-1536 | on | on | auto | 0.800 | 0.900 | 88.9 | 100.0 | 66.7 | 2200 |"
                                + " 1500/201 | 0.0090 |");
        assertThat(md).contains("## What I found");
        assertThat(md).contains("similarity threshold = 0 for the eval");
        // The hardcoded ✓ footnote was removed — the green build is the consistency proof, not a
        // coincidentally-true string in the report.
        assertThat(md).doesNotContain("✓");
    }

    @Test
    void render_sortsByEmbeddingThenRouterThenMultihopThenTopK() {
        // Deliberately out of order: oai before bge, on before off, topK 10/3/5.
        String md =
                ResultsWriter.render(
                        meta(),
                        List.of(
                                cell("oai-1536", true, false, "auto"),
                                cell("bge-384", false, false, "10"),
                                cell("bge-384", false, false, "3"),
                                cell("bge-384", false, false, "5")));

        // bge block precedes oai block; within bge, topK ascends 3 < 5 < 10.
        assertThat(md.indexOf("| bge-384 | off | off | 3 |"))
                .isLessThan(md.indexOf("| bge-384 | off | off | 5 |"))
                .isLessThan(md.indexOf("| bge-384 | off | off | 10 |"));
        assertThat(md.indexOf("| bge-384 | off | off | 10 |"))
                .isLessThan(md.indexOf("| oai-1536 | on |"));
    }

    @Test
    void requireDate_throwsWhenAbsent() {
        String prev = System.getProperty("eval.date");
        System.clearProperty("eval.date");
        try {
            assertThatThrownBy(ResultsWriter::requireDate)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("eval.date");
        } finally {
            if (prev != null) {
                System.setProperty("eval.date", prev);
            }
        }
    }

    @Test
    void requireDate_returnsWhenSet() {
        String prev = System.getProperty("eval.date");
        System.setProperty("eval.date", "2026-06-07");
        try {
            assertThat(ResultsWriter.requireDate()).isEqualTo("2026-06-07");
        } finally {
            if (prev == null) {
                System.clearProperty("eval.date");
            } else {
                System.setProperty("eval.date", prev);
            }
        }
    }

    private static CellResult cell(String embedding, boolean router, boolean multihop, String k) {
        return new CellResult(
                embedding, router, multihop, k, 0.5, 0.5, 0.0, 0.0, 0.0, 1000L, 100.0, 50.0, 0.001);
    }
}
