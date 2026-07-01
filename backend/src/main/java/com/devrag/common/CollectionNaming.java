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

    public static String of(String corpusId, int dim) {
        return "devrag_" + corpusId + "_" + dim;
    }
}
