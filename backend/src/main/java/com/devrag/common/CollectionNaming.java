package com.devrag.common;

import lombok.experimental.UtilityClass;

/**
 * Per-corpus Qdrant collection naming: {@code devrag_<corpusId>_<dim>} — ADR-003 dim-namespacing
 * extended with the corpus key (ADR-017 D8.2). Centralized so the retrieval query-path registry
 * ({@code CorpusVectorStores}) and the ingest collection-name override agree on the formula.
 *
 * <p><b>Quarkus is the deliberate exception.</b> Its collections keep their historical
 * provider-token names ({@code devrag_oai_1536} / {@code devrag_bge_m3_1024} — "name kept for
 * stability", ADR-003), which this formula does NOT reproduce. The query path special-cases {@link
 * CorpusIds#DEFAULT} to the auto-configured store, so {@link #of} is only ever called for
 * non-default corpora.
 */
@UtilityClass
public class CollectionNaming {

    /**
     * Marks a hybrid (named dense + sparse vectors) collection, so blue-green re-ingestion never
     * touches the live dense-only collection (ADR-017 D3). {@code EmbedDimGuard} strips it before
     * checking the dim suffix.
     */
    public static final String HYBRID_SUFFIX = "_h";

    public static String of(String corpusId, int dim) {
        return "devrag_" + corpusId + "_" + dim;
    }

    /**
     * Hybrid collection name: {@code devrag_<corpusId>_<dim>_h}. Unlike {@link #of}, this formula
     * applies to EVERY corpus — a Quarkus hybrid collection gets the normalized name (e.g. {@code
     * devrag_quarkus_1024_h}), retiring the legacy provider-token exception on its hybrid cutover.
     */
    public static String hybrid(String corpusId, int dim) {
        return of(corpusId, dim) + HYBRID_SUFFIX;
    }
}
