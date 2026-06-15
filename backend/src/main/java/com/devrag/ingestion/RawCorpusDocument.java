package com.devrag.ingestion;

import java.util.Map;

/**
 * One source document yielded by a {@link CorpusSource}, before chunking.
 *
 * <p>{@code metadata} carries source-level keys only — {@code file_path}, {@code source}, {@code
 * title}, {@code quarkus_ref}, {@code sensitivity}. Per-chunk keys ({@code chunk_id}, {@code
 * chunk_index}) are stamped downstream by {@code Chunker}.
 */
public record RawCorpusDocument(String text, Map<String, Object> metadata) {}
