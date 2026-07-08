package com.devrag.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Pure rendering of the Shakespeare report (no infra) — table shape + headline math. */
class ShakespeareResultsWriterTest {

    private static final List<ShakespeareArmResult> ARMS =
            List.of(
                    // sonnet-no-rag: knows the lines (quote-real 84%) but invents the FTLN (acc
                    // 5%).
                    new ShakespeareArmResult(
                            "sonnet-no-rag",
                            "claude-sonnet-4-6",
                            false,
                            38,
                            38,
                            0.84, // quoteRealRate
                            0.05, // citationAccuracy
                            0.03, // citedGoldenRate
                            Double.NaN, // recallRate (non-RAG)
                            1500, // meanLatencyMs
                            150,
                            60,
                            3.0,
                            15.0,
                            0.00135),
                    // haiku-rag: real quotes AND grounded citations, cheaper.
                    new ShakespeareArmResult(
                            "haiku-rag",
                            "claude-haiku-4-5",
                            true,
                            38,
                            38,
                            0.92, // quoteRealRate
                            0.79, // citationAccuracy
                            0.71, // citedGoldenRate
                            0.79, // recallRate
                            900, // meanLatencyMs
                            420,
                            55,
                            1.0,
                            5.0,
                            0.00069),
                    // opus-rag: near-perfect grounding, but the SAME correctness, at ~6× the cost.
                    new ShakespeareArmResult(
                            "opus-rag",
                            "claude-opus-4-8",
                            true,
                            38,
                            38,
                            1.0, // quoteRealRate
                            1.0, // citationAccuracy
                            0.71, // citedGoldenRate (same as haiku — recall-bound)
                            0.79, // recallRate
                            2400, // meanLatencyMs
                            450,
                            44,
                            5.0,
                            25.0,
                            0.00414));

    @Test
    void rendersArmTableAndHeadline() {
        var md = ShakespeareResultsWriter.render("2026-06-29", "Folger 7 plays", ARMS);

        assertThat(md).contains("# DevRAG Shakespeare citation/cost eval — 2026-06-29");
        assertThat(md).contains("| sonnet-no-rag | `claude-sonnet-4-6` | no |");
        assertThat(md).contains("| haiku-rag | `claude-haiku-4-5` | yes |");
        // Non-RAG arm has no recall cell.
        assertThat(md).contains("recall@K");
        // Headline: both know the lines, only RAG cites them.
        assertThat(md).contains("## Headline");
        assertThat(md).contains("Quote is real");
        assertThat(md).contains("79% vs 5%");
        assertThat(md).contains("Δ +74 pp");
        // baseline $0.00135 / headline $0.00069 ≈ 2.0× cheaper.
        assertThat(md).contains("cheaper");
        // Frontier+RAG ceiling: opus has the same cited-golden as haiku at ~6× the cost.
        assertThat(md).contains("| opus-rag | `claude-opus-4-8` | yes |");
        assertThat(md).contains("Frontier + RAG ceiling — opus-rag");
        assertThat(md).contains("6× the cost");
    }

    // The ceiling verdict must follow the data: a fixed "same correctness" template asserted
    // falsehoods on the 2026-07-07 run, where fable-rag's parse failures depressed its rates.
    @Test
    void ceilingVerdictWarnsOnLowAnsweredRate() {
        var fable =
                new ShakespeareArmResult(
                        "fable-rag",
                        "claude-fable-5",
                        true,
                        38,
                        17, // parse failures, not capability — must trigger the warning verdict
                        0.45,
                        0.45,
                        0.45,
                        0.79,
                        6300,
                        1850,
                        115,
                        10.0,
                        50.0,
                        0.02424);
        var md =
                ShakespeareResultsWriter.render(
                        "2026-07-07", "c", List.of(ARMS.get(0), ARMS.get(1), fable));

        assertThat(md)
                .contains("Frontier + RAG ceiling — fable-rag")
                .contains("⚠ This arm answered 17/38")
                .doesNotContain("Same correctness");
    }

    @Test
    void ceilingVerdictReportsHigherCorrectness() {
        var fable =
                new ShakespeareArmResult(
                        "fable-rag",
                        "claude-fable-5",
                        true,
                        38,
                        38,
                        1.0,
                        1.0,
                        0.79, // +8 pp over haiku's 0.71 — above the ±5 pp "same" band
                        0.79,
                        6300,
                        1850,
                        115,
                        10.0,
                        50.0,
                        0.02424);
        var md =
                ShakespeareResultsWriter.render(
                        "2026-07-07", "c", List.of(ARMS.get(0), ARMS.get(1), fable));

        assertThat(md)
                .contains("The bigger model buys +8 pp of correctness")
                .contains("retrieval recall (79%) is still the hard ceiling");
    }

    @Test
    void requiresDateAndArms() {
        assertThatThrownBy(() -> ShakespeareResultsWriter.render("", "c", ARMS))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ShakespeareResultsWriter.render("2026-06-29", "c", List.of()))
                .isInstanceOf(IllegalStateException.class);
    }
}
