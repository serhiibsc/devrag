package com.devrag.eval;

/**
 * Per-cell aggregate for the results table (ADR-018). Retrieval metrics ({@code meanRecallAtK},
 * {@code mrr}) are over the full golden set; the three answer-quality pass-rates ({@code
 * faithfulnessRate}, {@code relevanceRate}, {@code correctnessRate}) and latency/token/cost are
 * over the answer subset (Decision C). {@code kLabel} is the retrieval depth actually used — {@code
 * "3"/"5"/"10"} for router-off, {@code "auto"} (router-resolved) or {@code "per-sub"} (multi-hop)
 * otherwise — so the reader can see that Recall@3 and Recall@10 are not apples-to-apples.
 *
 * <p>The pass-rates are fractions in {@code [0, 1]} (share of subset answers the judge passed),
 * rendered as percentages by {@link ResultsWriter}: faithfulness (answer supported by the retrieved
 * context), relevance (answer in line with that context), correctness (answer agrees with the
 * curated reference) — Day-10, all Haiku-checked.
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
