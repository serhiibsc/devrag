package com.devrag.eval;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Renders the eval results document — pure formatting, no infra, so it is CI-unit-tested. Rows are
 * sorted embedding → router → multi-hop → topK so the comparisons (router on/off, the topK sweep,
 * the two embedding blocks) read row-adjacent rather than scattered.
 */
public final class ResultsWriter {

    private ResultsWriter() {}

    /**
     * The required run date (D9.4): sourced from {@code -Deval.date=YYYY-MM-DD}, never defaulted to
     * {@code now()} — a silent date would break reproducibility. Throws if absent.
     */
    public static String requireDate() {
        var date = System.getProperty("eval.date");
        if (date == null || date.isBlank()) {
            throw new IllegalStateException(
                    "eval.date is required (-Deval.date=YYYY-MM-DD); refusing to default to now()");
        }
        return date;
    }

    /** Writes {@code <experimentsDir>/results-<date>.md} and returns its path. */
    public static Path write(Path experimentsDir, ReportMeta meta, List<CellResult> cells) {
        var out = experimentsDir.resolve("results-" + meta.date() + ".md");
        MarkdownReport.writeFile(out, render(meta, cells));
        return out;
    }

    public static String render(ReportMeta meta, List<CellResult> cells) {
        if (meta.date() == null || meta.date().isBlank()) {
            throw new IllegalStateException("ReportMeta.date is required");
        }
        var md = new StringBuilder();
        appendPreamble(md, meta, cells);
        appendTable(md, cells);
        appendFooter(md);
        return md.toString();
    }

    private static void appendPreamble(StringBuilder md, ReportMeta meta, List<CellResult> cells) {
        md.append("# DevRAG evaluation — results ").append(meta.date()).append("\n\n");
        md.append("- Corpus: quarkusio/quarkus @ ").append(meta.corpusRef()).append('\n');
        md.append("- Retrieval metrics over the full golden set (")
                .append(meta.fullQuestionCount())
                .append(" questions); answer-quality and latency/cost over the ")
                .append(meta.subsetQuestionCount())
                .append("-question answer subset (Decision C).\n");
        md.append("- Answer quality (pass-rate %, Haiku-checked): faith% = faithfulness (answer")
                .append(
                        " supported by the retrieved context), rel% = relevance (answer in line with")
                .append(" that context for the query), corr% = correctness (answer agrees with the")
                .append(" curated reference answer).\n");
        md.append("- Answer model: ").append(meta.answerModel()).append('\n');
        md.append("- Embeddings: ")
                .append(meta.embeddingOpenAi())
                .append(" vs ")
                .append(meta.embeddingOllama())
                .append('\n');
        md.append("- Variant matrix: ")
                .append(cells.size())
                .append(
                        " cells (24→12: router-on and multi-hop-on each collapse the topK axis).\n");
        md.append("- Retrieval similarity threshold = 0 for the eval: Recall@K / MRR see the true")
                .append(" top-k. The production 0.5 floor is a separate precision guard (and is")
                .append(" embedding-model-specific — a shared constant near-empties a lower-scored")
                .append(" model).\n\n");
    }

    private static void appendTable(StringBuilder md, List<CellResult> cells) {
        md.append(
                MarkdownReport.row(
                        "embedding",
                        "router",
                        "multihop",
                        "topK",
                        "Recall@K",
                        "MRR",
                        "faith%",
                        "rel%",
                        "corr%",
                        "p50 (ms)",
                        "in/out tok",
                        "$est"));
        md.append("|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (var c : sorted(cells)) {
            md.append(
                    MarkdownReport.row(
                            c.embedding(),
                            onOff(c.router()),
                            onOff(c.multihop()),
                            c.kLabel(),
                            fixed(c.meanRecallAtK(), 3),
                            fixed(c.mrr(), 3),
                            MarkdownReport.pctOneDecimal(c.faithfulnessRate()),
                            MarkdownReport.pctOneDecimal(c.relevanceRate()),
                            MarkdownReport.pctOneDecimal(c.correctnessRate()),
                            Long.toString(c.p50LatencyMs()),
                            Math.round(c.meanInputTokens())
                                    + "/"
                                    + Math.round(c.meanOutputTokens()),
                            fixed(c.estUsd(), 4)));
        }
    }

    private static void appendFooter(StringBuilder md) {
        md.append("\nRecall@K uses the K in the topK column (3/5/10 = router-off; `auto` =")
                .append(" router-resolved; `per-sub` = multi-hop per-sub depth). Recall@3 and")
                .append(" Recall@10 are not directly comparable; MRR is K-independent.\n\n");
        md.append("## What I found\n\n_Filled in by hand after the run._\n");
    }

    private static List<CellResult> sorted(List<CellResult> cells) {
        return cells.stream()
                .sorted(
                        Comparator.comparing(CellResult::embedding)
                                .thenComparing(CellResult::router)
                                .thenComparing(CellResult::multihop)
                                .thenComparingInt(c -> topKOrder(c.kLabel())))
                .toList();
    }

    /** Numeric topK sorts ascending; non-numeric labels (auto / per-sub) sort last. */
    private static int topKOrder(String kLabel) {
        try {
            return Integer.parseInt(kLabel);
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    private static String onOff(boolean value) {
        return value ? "on" : "off";
    }

    private static String fixed(double value, int decimals) {
        return String.format(Locale.ROOT, "%." + decimals + "f", value);
    }
}
