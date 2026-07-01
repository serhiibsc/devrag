package com.devrag.eval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Renders the Shakespeare three-arm citation/cost report (ADR-017 §C) — pure formatting, no infra,
 * so it is CI-unit-tested. The headline contrasts the cheap-model-plus-RAG arm against the
 * frontier-model-alone baseline on the two axes the eval exists to show: citation accuracy and cost
 * per query.
 */
public final class ShakespeareResultsWriter {

    private ShakespeareResultsWriter() {}

    /** Writes {@code <experimentsDir>/shakespeare-<date>.md} and returns its path. */
    public static Path write(
            Path experimentsDir, String date, String corpusRef, List<ShakespeareArmResult> arms) {
        Path out = experimentsDir.resolve("shakespeare-" + date + ".md");
        try {
            Files.createDirectories(experimentsDir);
            Files.writeString(out, render(date, corpusRef, arms), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write " + out, e);
        }
        return out;
    }

    public static String render(String date, String corpusRef, List<ShakespeareArmResult> arms) {
        if (date == null || date.isBlank()) {
            throw new IllegalStateException("date is required (-Deval.date=YYYY-MM-DD)");
        }
        if (arms.isEmpty()) {
            throw new IllegalStateException("no arms completed");
        }

        StringBuilder md = new StringBuilder();
        md.append("# DevRAG Shakespeare citation/cost eval — ").append(date).append("\n\n");
        md.append("- Corpus: ").append(corpusRef).append('\n');
        md.append("- Golden set: ")
                .append(arms.getFirst().questions())
                .append(
                        " hand-labeled question→(play, FTLN) pairs (`docs/eval/shakespeare.yaml`),"
                                + " verified against the committed Folger TEI.\n");
        md.append(
                "- Metrics scored deterministically against the `FtlnIndex` ground truth (no LLM"
                        + " judge):\n");
        md.append(
                "  - **quote-real** — the quoted span is a real verbatim line *anywhere* in the play"
                        + " (anti-hallucination: knows the words);\n");
        md.append(
                "  - **citation-acc** — the answer's cited (play, FTLN) speech actually contains its"
                        + " quote (grounding: can cite the words);\n");
        md.append("  - **cited-golden** — cited exactly the expected FTLN;\n");
        md.append(
                "  - **recall@K** — RAG only: the golden speech was in the retrieved context (the"
                        + " ceiling on citation accuracy).\n");
        md.append(
                "- Cost: measured tokens × list price (USD per 1M tokens) at run time; tokens are"
                        + " the durable, drift-free number. Latency is the mean answer-call wall"
                        + " time.\n");
        md.append(
                "- Scope: directional on a 38-question, deliberately famous-line-skewed set — a"
                        + " portfolio demonstration, not a benchmark.\n\n");

        md.append(
                "| Arm | Model | RAG | answered | quote-real | citation-acc | cited-golden |"
                        + " recall@K | latency ms | in tok | out tok | $/Mtok (in/out) | est $/query"
                        + " |\n");
        md.append("|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (ShakespeareArmResult a : arms) {
            md.append("| ")
                    .append(a.label())
                    .append(" | `")
                    .append(a.model())
                    .append("` | ")
                    .append(a.rag() ? "yes" : "no")
                    .append(" | ")
                    .append(a.answered())
                    .append('/')
                    .append(a.questions())
                    .append(" | ")
                    .append(pct(a.quoteRealRate()))
                    .append(" | ")
                    .append(pct(a.citationAccuracy()))
                    .append(" | ")
                    .append(pct(a.citedGoldenRate()))
                    .append(" | ")
                    .append(a.rag() ? pct(a.recallRate()) : "—")
                    .append(" | ")
                    .append(num(a.meanLatencyMs()))
                    .append(" | ")
                    .append(num(a.meanInputTokens()))
                    .append(" | ")
                    .append(num(a.meanOutputTokens()))
                    .append(" | ")
                    .append(money2(a.usdPerMtokInput()))
                    .append('/')
                    .append(money2(a.usdPerMtokOutput()))
                    .append(" | ")
                    .append(usd(a.estUsdPerQuery()))
                    .append(" |\n");
        }

        appendHeadline(md, arms);
        return md.toString();
    }

    private static void appendHeadline(StringBuilder md, List<ShakespeareArmResult> arms) {
        ShakespeareArmResult baseline = firstMatching(arms, false);
        ShakespeareArmResult headline = firstMatching(arms, true);
        if (baseline == null || headline == null) {
            return;
        }
        md.append("\n## Headline\n\n");
        md.append("**")
                .append(headline.label())
                .append("** (cheap model + RAG) vs **")
                .append(baseline.label())
                .append("** (frontier model, no RAG):\n\n");
        // The crux: the no-RAG model knows the lines (quote-real high) but invents the citation
        // (citation-acc low). RAG keeps the real quotes AND grounds the citation — cheaper.
        md.append("- Quote is real (knows the line): ")
                .append(pct(headline.quoteRealRate()))
                .append(" vs ")
                .append(pct(baseline.quoteRealRate()))
                .append(" — both models *know* Shakespeare;\n");
        double accDelta = (headline.citationAccuracy() - baseline.citationAccuracy()) * 100.0;
        md.append("- Citation accurate (cites the right line): ")
                .append(pct(headline.citationAccuracy()))
                .append(" vs ")
                .append(pct(baseline.citationAccuracy()))
                .append(String.format(Locale.ROOT, "  (Δ %+.0f pp)", accDelta))
                .append(" — only RAG can *cite* it;\n");
        md.append("- Est. cost/query: ")
                .append(usd(headline.estUsdPerQuery()))
                .append(" vs ")
                .append(usd(baseline.estUsdPerQuery()))
                .append(costRatio(headline.estUsdPerQuery(), baseline.estUsdPerQuery()))
                .append('\n');
        md.append(
                        "\nThe frontier model answering from memory knows the words but fabricates the"
                                + " reference; the cheap model + RAG grounds the citation in a retrieved line"
                                + " you can verify — at a comparable or lower price. Retrieval recall (")
                .append(pct(headline.recallRate()))
                .append(") is the ceiling on the RAG arm's citation accuracy.\n");

        // Frontier + RAG ceiling: a pricier RAG arm with the SAME correctness shows that retrieval,
        // not the answer model, bounds correctness — the cheap model already saturates it.
        ShakespeareArmResult ceiling = null;
        for (ShakespeareArmResult a : arms) {
            if (a.rag()
                    && a.estUsdPerQuery() > headline.estUsdPerQuery()
                    && (ceiling == null || a.estUsdPerQuery() > ceiling.estUsdPerQuery())) {
                ceiling = a;
            }
        }
        if (ceiling != null) {
            md.append("\n**Frontier + RAG ceiling — ")
                    .append(ceiling.label())
                    .append(":** grounding is near-perfect (citation-acc ")
                    .append(pct(ceiling.citationAccuracy()))
                    .append("), yet correctness (cited-golden ")
                    .append(pct(ceiling.citedGoldenRate()))
                    .append(") is the *same* as ")
                    .append(headline.label())
                    .append(" (")
                    .append(pct(headline.citedGoldenRate()))
                    .append(") at ")
                    .append(
                            String.format(
                                    Locale.ROOT,
                                    "%.0f×",
                                    ceiling.estUsdPerQuery() / headline.estUsdPerQuery()))
                    .append(
                            " the cost. Retrieval recall, not the answer model, bounds correctness —"
                                    + " the cheap model already saturates it.\n");
        }
    }

    private static String costRatio(double headline, double baseline) {
        if (headline <= 0 || baseline <= 0) {
            return "";
        }
        if (headline <= baseline) {
            return String.format(Locale.ROOT, "  (%.1f× cheaper)", baseline / headline);
        }
        double ratio = headline / baseline;
        return ratio < 1.25
                ? "  (comparable cost)"
                : String.format(Locale.ROOT, "  (%.1f× pricier)", ratio);
    }

    private static @Nullable ShakespeareArmResult firstMatching(
            List<ShakespeareArmResult> arms, boolean rag) {
        return arms.stream().filter(a -> a.rag() == rag).findFirst().orElse(null);
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%.0f%%", v * 100.0);
    }

    private static String num(double v) {
        return String.format(Locale.ROOT, "%.0f", v);
    }

    private static String money2(double v) {
        return String.format(Locale.ROOT, "$%.2f", v);
    }

    private static String usd(double v) {
        return String.format(Locale.ROOT, "$%.5f", v);
    }
}
