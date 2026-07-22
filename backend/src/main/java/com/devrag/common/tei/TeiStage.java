package com.devrag.common.tei;

import org.jspecify.annotations.Nullable;

/** One standalone {@code <stage>} direction (not a {@code <stage>} nested inside a speech). */
public record TeiStage(
        @Nullable String id, @Nullable String act, @Nullable String scene, String text)
        implements TeiNode {}
