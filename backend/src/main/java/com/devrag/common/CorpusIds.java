package com.devrag.common;

import lombok.experimental.UtilityClass;

/**
 * Stable corpus identifiers shared across ingestion, retrieval, and the agent — the single source
 * of truth for the {@code corpusId} that keys {@code CorpusSource} selection, the per-corpus
 * collection name ({@link CollectionNaming}), and the query-time corpus selector. {@link #DEFAULT}
 * is the Quarkus measurement corpus, so a corpus-less request stays byte-for-byte the legacy path.
 */
@UtilityClass
public class CorpusIds {

    public static final String QUARKUS = "quarkus";
    public static final String DRAMA = "drama";

    /** The corpus a request targets when none is supplied (keeps the existing Quarkus path). */
    public static final String DEFAULT = QUARKUS;

    /**
     * Selector sentinel (not a corpus): "let the {@code CorpusRouter} pick" (ADR-017 A4). Accepted
     * on the {@code corpus} request field / MCP arg; resolved to a concrete id by the router.
     */
    public static final String AUTO = "auto";
}
