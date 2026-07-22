package com.devrag.eval;

/** Header inputs for the results document. {@code date} is required (reproducibility). */
public record ReportMeta(
        String date,
        String corpusRef,
        int fullQuestionCount,
        int subsetQuestionCount,
        String answerModel,
        String embeddingOpenAi,
        String embeddingOllama) {}
