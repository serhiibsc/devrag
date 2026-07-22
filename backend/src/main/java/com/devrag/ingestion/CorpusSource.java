package com.devrag.ingestion;

import java.util.List;

/**
 * Pluggable ingestion head: yields raw corpus documents (source text + source-level metadata);
 * everything downstream (chunking, deterministic ids, embedding, {@code VectorStore.add()}) is
 * corpus-agnostic. {@link #corpusId()} is stable identity only — the collection name is corpus ×
 * embedding dim, composed on the write side, never here.
 */
public interface CorpusSource {

    /** Stable corpus identity (e.g. "quarkus"). Not the collection name. */
    String corpusId();

    /** Loads every source document in the corpus. */
    List<RawCorpusDocument> load();
}
