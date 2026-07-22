/**
 * Evaluation harness: golden-set loading, offline metric computation, and the variant sweep over
 * the RAG pipeline. A measurement module, inert in serving — its runner is Spring-profile gated.
 */
@ApplicationModule
@NullMarked
package com.devrag.eval;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
