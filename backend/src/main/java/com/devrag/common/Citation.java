package com.devrag.common;

import org.jspecify.annotations.Nullable;

/**
 * Server-hydrated citation (invariant #14 — the LLM returns only indices). {@code ftln} is the
 * Folger Through Line Number for drama-corpus citations (stamped from {@code ftln_start} metadata),
 * giving the verifiable line id; null for corpora without it (e.g. Quarkus).
 *
 * <p>{@code url} is the precise "exact match" link (a browser text fragment highlighting the quoted
 * phrase when available). {@code contextUrl} is the drama "speech start" link — the Folger
 * per-speech anchor for reading the whole speech in context; null for Quarkus and when it would
 * duplicate {@code url} (ADR-0009 D9.5: the two Folger highlighters can't co-render in one URL, so
 * they're exposed as two links).
 */
public record Citation(
        int id,
        String title,
        String section,
        String url,
        @Nullable String contextUrl,
        String snippet,
        double score,
        @Nullable Integer ftln) {}
