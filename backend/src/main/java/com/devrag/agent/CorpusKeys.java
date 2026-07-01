package com.devrag.agent;

/**
 * Public {@code corpus.*} advisor-context keys (ADR-017 multi-corpus selector + filter). In the
 * named-interface package (not {@code .internal}) so they cross the module boundary cleanly. Both
 * ride the advisor → {@code Query.context()} copy that {@code routing.minScore} already uses, so
 * neither needs {@code ContextRegistry} registration (that mechanism is the MDC-string log mirror).
 */
public final class CorpusKeys {

    private CorpusKeys() {}

    /** The corpus id the retriever should target (String); absent → {@code CorpusIds.DEFAULT}. */
    public static final String CTX_CORPUS = "corpus.id";

    /**
     * The metadata {@code FilterSpec} the retriever should apply (object value); absent → no
     * filter. Inherited by multi-hop sub-queries via the per-sub context copy.
     */
    public static final String CTX_FILTER = "corpus.filter";
}
