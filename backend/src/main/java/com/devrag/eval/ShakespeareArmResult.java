package com.devrag.eval;

/**
 * One arm's aggregated Shakespeare-eval result (ADR-017 §C). An arm is a (model, RAG?) pair; the
 * quality metrics are means over the golden set, scored deterministically against {@link
 * FtlnIndex}.
 *
 * @param label arm label (e.g. {@code haiku-rag})
 * @param model Anthropic model id used for the answer call
 * @param rag whether the arm retrieved drama context before answering
 * @param questions golden-set size attempted
 * @param answered count that produced a usable (ftln, quote)
 * @param quoteRealRate share whose quote is a real verbatim line <em>anywhere</em> in the play
 *     (anti-hallucination) — a memory model scores high here yet low on citation accuracy
 * @param citationAccuracy share whose cited (play, FTLN) speech actually contains the quote — the
 *     headline axis (a grounded answer cites a real line; a memorized one fabricates the FTLN)
 * @param citedGoldenRate share that cited exactly the golden FTLN
 * @param recallRate RAG only: share where the golden speech was in the retrieved context (Recall@K)
 *     — the retrieval ceiling on citation accuracy; {@code NaN} for non-RAG arms
 * @param meanLatencyMs mean answer-call latency in ms
 * @param meanInputTokens mean prompt tokens per question
 * @param meanOutputTokens mean completion tokens per question
 * @param usdPerMtokInput list input price (USD per 1M tokens) for this arm's model
 * @param usdPerMtokOutput list output price (USD per 1M tokens) for this arm's model
 * @param estUsdPerQuery mean estimated USD per question = (inTok·inPrice + outTok·outPrice)/1e6
 */
public record ShakespeareArmResult(
        String label,
        String model,
        boolean rag,
        int questions,
        int answered,
        double quoteRealRate,
        double citationAccuracy,
        double citedGoldenRate,
        double recallRate,
        double meanLatencyMs,
        double meanInputTokens,
        double meanOutputTokens,
        double usdPerMtokInput,
        double usdPerMtokOutput,
        double estUsdPerQuery) {}
