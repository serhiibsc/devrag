/**
 * Evaluation harness (ADR-018): golden-set loading + offline metric computation. Reads the {@code
 * docs/eval/questions.yaml} golden set and (in later steps) drives the RAG pipeline across the
 * variant sweep. A measurement module, inert in serving — its runner is Spring-profile gated.
 */
@ApplicationModule
@NullMarked
package com.devrag.eval;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
