package com.devrag.common.tei;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One {@code <sp>} speech. {@code text} is the stripped dialogue body ({@code <w>/<c>/<pc>} leaves,
 * {@code <speaker>} excluded); {@code lines} carry the FTLN line offsets shifted to align with it.
 * {@code headFtln}/{@code headLoc} are the speech-head milestone (first {@code <milestone
 * unit="ftln">}) — the citation anchor.
 */
public record TeiSpeech(
        @Nullable String id,
        @Nullable String who,
        @Nullable Integer headFtln,
        @Nullable String headLoc,
        @Nullable String act,
        @Nullable String scene,
        String text,
        List<TeiLine> lines)
        implements TeiNode {}
