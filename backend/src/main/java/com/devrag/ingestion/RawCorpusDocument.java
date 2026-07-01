package com.devrag.ingestion;

import java.util.List;
import java.util.Map;

/**
 * One source document yielded by a {@link CorpusSource}, before chunking.
 *
 * <p>{@code metadata} carries source-level keys only — {@code file_path}, {@code source}, {@code
 * title}, {@code quarkus_ref}, {@code sensitivity}. Per-chunk keys ({@code chunk_id}, {@code
 * chunk_index}, {@code section_anchor}) are stamped downstream by {@code Chunker}.
 *
 * <p>{@code sections} is optional structure for section-aware corpora (the Quarkus AsciiDoc head):
 * when non-empty, {@code Chunker} splits each section independently — keeping one file-global
 * {@code chunk_index} so point ids stay deterministic and the eval golden set still matches {@code
 * file_path} — and overrides each chunk's {@code source} to the section's GitHub anchor. Empty for
 * flat corpora (Folger speeches), which fall back to whole-{@code text} chunking.
 */
public record RawCorpusDocument(
        String text, Map<String, Object> metadata, List<DocSection> sections) {

    public RawCorpusDocument(String text, Map<String, Object> metadata) {
        this(text, metadata, List.of());
    }
}
