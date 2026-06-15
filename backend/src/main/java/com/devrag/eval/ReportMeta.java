package com.devrag.eval;

/**
 * Header inputs for the results document (ADR-018). {@code date} is required (D9.4
 * reproducibility).
 */
public record ReportMeta(
        String date,
        String corpusRef,
        int fullQuestionCount,
        int subsetQuestionCount,
        String answerModel,
        String embeddingOpenAi,
        String embeddingOllama) {}
