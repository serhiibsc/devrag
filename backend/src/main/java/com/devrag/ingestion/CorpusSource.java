package com.devrag.ingestion;

import java.util.List;

/**
 * Pluggable ingestion head (ADR-017). A {@code CorpusSource} yields raw corpus documents (source
 * text + source-level metadata); everything downstream — chunking, deterministic chunk IDs
 * (ADR-008), Resilience4j embedding, {@code VectorStore.add()} (ADR-007) — is corpus-agnostic.
 *
 * <p>Intra-module seam: impls live alongside this interface in {@code com.devrag.ingestion}, so no
 * Modulith named-interface package is required.
 *
 * <p>{@link #corpusId()} is stable identity only ("quarkus", later "personal"). The Qdrant
 * collection name is corpus × embedding dim (ADR-003) — composed on the write side per profile,
 * never here, so the loader stays profile- and dim-agnostic.
 */
public interface CorpusSource {

    /** Stable corpus identity (e.g. "quarkus"). Not the collection name. */
    String corpusId();

    /** Loads every source document in the corpus. */
    List<RawCorpusDocument> load();
}
