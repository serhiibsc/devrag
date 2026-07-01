package com.devrag.retrieval;

import org.jspecify.annotations.Nullable;

/**
 * Metadata payload-filter spec carried into {@link RetrievalService#retrieve} (the drama
 * character/act/scene filter and ADR-017 D2 sensitivity). <b>Data only</b> — the Qdrant {@code
 * Filter.Expression} is built inside the retrieval module (invariant 15), never in {@code agent}.
 * Each non-null field is an exact-match (Qdrant keyword) constraint; a null field places no
 * constraint on that key. A future temporal range (D2) would add numeric from/to fields (GTE/LTE,
 * never numeric EQ).
 */
public record FilterSpec(
        @Nullable String character,
        @Nullable String act,
        @Nullable String scene,
        @Nullable String sensitivity) {

    private static final FilterSpec NONE = new FilterSpec(null, null, null, null);

    public static FilterSpec none() {
        return NONE;
    }

    public boolean isEmpty() {
        return character == null && act == null && scene == null && sensitivity == null;
    }
}
