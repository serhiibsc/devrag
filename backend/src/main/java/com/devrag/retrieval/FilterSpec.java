package com.devrag.retrieval;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Metadata payload-filter spec carried into {@link RetrievalService#retrieve} (the drama
 * character/act/scene filter and ADR-017 D2 sensitivity). <b>Data only</b> — the Qdrant {@code
 * Filter.Expression} is built inside the retrieval module (invariant 15), never in {@code agent}.
 * {@code characters} matches ANY of the listed speakers (Qdrant match-any), so a question about an
 * exchange between named characters can retrieve all their lines; an empty list places no character
 * constraint. Each non-null scalar field is an exact-match (Qdrant keyword) constraint; a null
 * field places no constraint on that key. A future temporal range (D2) would add numeric from/to
 * fields (GTE/LTE, never numeric EQ).
 */
public record FilterSpec(
        List<String> characters,
        @Nullable String act,
        @Nullable String scene,
        @Nullable String sensitivity) {

    public FilterSpec {
        characters = characters == null ? List.of() : List.copyOf(characters);
    }

    private static final FilterSpec NONE = new FilterSpec(List.of(), null, null, null);

    public static FilterSpec none() {
        return NONE;
    }

    public boolean isEmpty() {
        return characters.isEmpty() && act == null && scene == null && sensitivity == null;
    }
}
