package com.devrag.common;

import org.jspecify.annotations.Nullable;

/**
 * Drama-corpus metadata filter carried on a {@link QueryRequest} (REST body / MCP). Maps 1:1 to the
 * retrieval module's {@code FilterSpec} (the agent converts it; {@code common} stays free of any
 * retrieval dependency). Each non-null field is an exact-match constraint (e.g. {@code
 * character="HAMLET"}); all null → no filter.
 */
public record DramaFilter(
        @Nullable String character, @Nullable String act, @Nullable String scene) {}
