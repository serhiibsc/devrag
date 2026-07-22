package com.devrag.eval;

/**
 * Per-cell aggregate for the results table. Retrieval metrics ({@code meanRecallAtK}, {@code mrr})
 * are over the full golden set; the three answer-quality pass-rates and latency/token/cost are over
 * the answer subset. {@code kLabel} is the retrieval depth used ({@code "3"/"5"/"10"}, {@code
 * "auto"}, or {@code "per-sub"}), so the reader sees that Recall@3 and Recall@10 aren't
 * apples-to-apples.
 *
 * <p>Pass-rates are fractions in {@code [0, 1]} rendered as percentages by {@link ResultsWriter}:
 * faithfulness (answer supported by context), relevance (in line with it), correctness (agrees with
 * the reference) — all Haiku-checked.
 */
public record CellResult(
        String embedding,
        boolean router,
        boolean multihop,
        String kLabel,
        double meanRecallAtK,
        double mrr,
        double faithfulnessRate,
        double relevanceRate,
        double correctnessRate,
        long p50LatencyMs,
        double meanInputTokens,
        double meanOutputTokens,
        double estUsd) {}
