package com.devrag.eval;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Renders the Shakespeare multi-arm citation/cost report — pure formatting, no infra, so it is
 * CI-unit-tested. The headline contrasts the cheap-model-plus-RAG arm against the
 * frontier-model-alone baseline on the two axes the eval exists to show: citation accuracy and cost
 * per query. The ceiling paragraph's claims are computed from the data, never asserted from a
 * template — an arm with parse failures must not be narrated as a capability result.
 */
public final class ShakespeareResultsWriter {

    /**
     * Below this answered fraction, an arm's misses read as harness/parse failures, not capability.
     */
    private static final double MIN_ANSWERED_FRACTION = 0.9;

    /**
     * Correctness deltas within this band (pp) read as a tie — retrieval is the binding constraint.
     */
    private static final double CORRECTNESS_TIE_BAND_PP = 5.0;

    /** A cost ratio below this reads as "comparable" rather than "pricier". */
    private static final double COMPARABLE_COST_RATIO = 1.25;

    private ShakespeareResultsWriter() {}

    /** Writes {@code <experimentsDir>/shakespeare-<date>.md} and returns its path. */
    public static Path write(
            Path experimentsDir, String date, String corpusRef, List<ShakespeareArmResult> arms) {
        var out = experimentsDir.resolve("shakespeare-" + date + ".md");
        MarkdownReport.writeFile(out, render(date, corpusRef, arms));
        return out;
    }

    public static String render(String date, String corpusRef, List<ShakespeareArmResult> arms) {
        if (date == null || date.isBlank()) {
            throw new IllegalStateException("date is required (-Deval.date=YYYY-MM-DD)");
        }
        if (arms.isEmpty()) {
            throw new IllegalStateException("no arms completed");
        }
        var md = new StringBuilder();
        appendPreamble(md, date, corpusRef, arms);
        appendTable(md, arms);
        appendHeadline(md, arms);
        return md.toString();
    }

    private static void appendPreamble(
            StringBuilder md, String date, String corpusRef, List<ShakespeareArmResult> arms) {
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
                "  - **verbatim** — the quoted span is a real, word-for-word line *anywhere* in the"
                        + " play (anti-hallucination: knows the words);\n");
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
                "- Scope: directional on a 50-question set (famous lines + deliberate deep cuts) — a"
                        + " portfolio demonstration, not a benchmark.\n\n");
    }

    private static void appendTable(StringBuilder md, List<ShakespeareArmResult> arms) {
        md.append(
                MarkdownReport.row(
                        "Arm",
                        "Model",
                        "RAG",
                        "answered",
                        "verbatim",
                        "citation-acc",
                        "cited-golden",
                        "recall@K",
                        "latency ms",
                        "in tok",
                        "out tok",
                        "$/Mtok (in/out)",
                        "est $/query"));
        md.append("|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (var a : arms) {
            md.append(
                    MarkdownReport.row(
                            a.label(),
                            "`" + a.model() + "`",
                            a.rag() ? "yes" : "no",
                            a.answered() + "/" + a.questions(),
                            MarkdownReport.pctWhole(a.quoteRealRate()),
                            MarkdownReport.pctWhole(a.citationAccuracy()),
                            MarkdownReport.pctWhole(a.citedGoldenRate()),
                            a.rag() ? MarkdownReport.pctWhole(a.recallRate()) : "—",
                            num(a.meanLatencyMs()),
                            num(a.meanInputTokens()),
                            num(a.meanOutputTokens()),
                            money2(a.usdPerMtokInput()) + "/" + money2(a.usdPerMtokOutput()),
                            usd(a.estUsdPerQuery())));
        }
    }

    private static void appendHeadline(StringBuilder md, List<ShakespeareArmResult> arms) {
        var baseline = firstMatching(arms, false);
        var headline = firstMatching(arms, true);
        if (baseline == null || headline == null) {
            return;
        }
        appendComparison(md, baseline, headline);
        appendCeiling(md, arms, headline);
    }

    private static void appendComparison(
            StringBuilder md, ShakespeareArmResult baseline, ShakespeareArmResult headline) {
        md.append("\n## Headline\n\n");
        md.append(
                "**%s** (cheap model + RAG) vs **%s** (frontier model, no RAG):\n\n"
                        .formatted(headline.label(), baseline.label()));
        // The crux: the no-RAG model knows the lines (verbatim high) but invents the citation
        // (citation-acc low). RAG keeps the real quotes AND grounds the citation — cheaper.
        md.append(
                "- Quote is real (knows the line): %s vs %s — both models *know* Shakespeare;\n"
                        .formatted(
                                MarkdownReport.pctWhole(headline.quoteRealRate()),
                                MarkdownReport.pctWhole(baseline.quoteRealRate())));
        double accDelta = (headline.citationAccuracy() - baseline.citationAccuracy()) * 100.0;
        md.append(
                String.format(
                        Locale.ROOT,
                        "- Citation accurate (cites the right line): %s vs %s  (Δ %+.0f pp) — only"
                                + " RAG can *cite* it;\n",
                        MarkdownReport.pctWhole(headline.citationAccuracy()),
                        MarkdownReport.pctWhole(baseline.citationAccuracy()),
                        accDelta));
        md.append(
                "- Est. cost/query: %s vs %s%s\n"
                        .formatted(
                                usd(headline.estUsdPerQuery()),
                                usd(baseline.estUsdPerQuery()),
                                costRatio(headline.estUsdPerQuery(), baseline.estUsdPerQuery())));
        md.append(
                ("\nThe frontier model answering from memory knows the words but fabricates the"
                                + " reference; the cheap model + RAG grounds the citation in a retrieved"
                                + " line you can verify — at a comparable or lower price. Retrieval recall"
                                + " (%s) is the ceiling on the RAG arm's citation accuracy.\n")
                        .formatted(MarkdownReport.pctWhole(headline.recallRate())));
    }

    private static void appendCeiling(
            StringBuilder md, List<ShakespeareArmResult> arms, ShakespeareArmResult headline) {
        // Frontier + RAG ceiling: a pricier RAG arm with the SAME correctness shows that retrieval,
        // not the answer model, bounds correctness — the cheap model already saturates it.
        ShakespeareArmResult ceiling = null;
        for (var a : arms) {
            if (a.rag()
                    && a.estUsdPerQuery() > headline.estUsdPerQuery()
                    && (ceiling == null || a.estUsdPerQuery() > ceiling.estUsdPerQuery())) {
                ceiling = a;
            }
        }
        if (ceiling != null) {
            md.append(
                    String.format(
                            Locale.ROOT,
                            "\n**Frontier + RAG ceiling — %s:** citation-acc %s, cited-golden %s vs"
                                    + " %s's %s, at %.0f× the cost. %s\n",
                            ceiling.label(),
                            MarkdownReport.pctWhole(ceiling.citationAccuracy()),
                            MarkdownReport.pctWhole(ceiling.citedGoldenRate()),
                            headline.label(),
                            MarkdownReport.pctWhole(headline.citedGoldenRate()),
                            ceiling.estUsdPerQuery() / headline.estUsdPerQuery(),
                            ceilingVerdict(ceiling, headline)));
        }
    }

    /**
     * The ceiling arm's conclusion, computed from the data: parse trouble → warn; ~equal
     * correctness → retrieval is the binding constraint; higher → the bigger model buys headroom;
     * lower → an anomaly worth investigating before narrating.
     */
    private static String ceilingVerdict(
            ShakespeareArmResult ceiling, ShakespeareArmResult headline) {
        if (ceiling.questions() > 0
                && ceiling.answered() < ceiling.questions() * MIN_ANSWERED_FRACTION) {
            return """
                    ⚠ This arm answered %d/%d — the misses are usually output-parsing failures, \
                    not capability; fix the harness and re-run before reading this row."""
                    .formatted(ceiling.answered(), ceiling.questions());
        }
        double deltaPp = (ceiling.citedGoldenRate() - headline.citedGoldenRate()) * 100.0;
        if (Math.abs(deltaPp) <= CORRECTNESS_TIE_BAND_PP) {
            return "Same correctness at a multiple of the price: retrieval recall, not the answer"
                    + " model, bounds correctness — the cheap model already saturates it.";
        }
        if (deltaPp > 0) {
            return String.format(
                    Locale.ROOT,
                    "The bigger model buys %+.0f pp of correctness — retrieval recall (%s) is still"
                            + " the hard ceiling.",
                    deltaPp,
                    MarkdownReport.pctWhole(ceiling.recallRate()));
        }
        return "⚠ Correctness below the cheap arm — investigate (parse failures, refusals, or"
                + " prompt mismatch) before reading capability into this row.";
    }

    private static String costRatio(double headline, double baseline) {
        if (headline <= 0 || baseline <= 0) {
            return "";
        }
        if (headline <= baseline) {
            return String.format(Locale.ROOT, "  (%.1f× cheaper)", baseline / headline);
        }
        double ratio = headline / baseline;
        return ratio < COMPARABLE_COST_RATIO
                ? "  (comparable cost)"
                : String.format(Locale.ROOT, "  (%.1f× pricier)", ratio);
    }

    private static @Nullable ShakespeareArmResult firstMatching(
            List<ShakespeareArmResult> arms, boolean rag) {
        return arms.stream().filter(a -> a.rag() == rag).findFirst().orElse(null);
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
