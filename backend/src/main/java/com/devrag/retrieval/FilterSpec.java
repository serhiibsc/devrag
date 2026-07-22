package com.devrag.retrieval;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Metadata payload-filter spec carried into {@link RetrievalService#retrieve} (drama
 * character/act/scene + sensitivity). <b>Data only</b> — the Qdrant {@code Filter.Expression} is
 * built inside the retrieval module, never in {@code agent}. {@code characters} matches ANY listed
 * speaker (empty list = no constraint); each non-null scalar is an exact-match keyword. {@code
 * play} narrows to one play by title-case name (e.g. {@code "Macbeth"}).
 */
public record FilterSpec(
        List<String> characters,
        @Nullable String act,
        @Nullable String scene,
        @Nullable String sensitivity,
        @Nullable String play) {

    public FilterSpec {
        characters = characters == null ? List.of() : List.copyOf(characters);
    }

    /** Backward-compatible spec with no {@code play} constraint. */
    public FilterSpec(
            List<String> characters,
            @Nullable String act,
            @Nullable String scene,
            @Nullable String sensitivity) {
        this(characters, act, scene, sensitivity, null);
    }

    private static final FilterSpec NONE = new FilterSpec(List.of(), null, null, null, null);

    public static FilterSpec none() {
        return NONE;
    }

    public boolean isEmpty() {
        return characters.isEmpty()
                && act == null
                && scene == null
                && sensitivity == null
                && play == null;
    }
}
