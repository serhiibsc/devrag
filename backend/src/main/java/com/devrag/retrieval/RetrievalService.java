package com.devrag.retrieval;

import com.devrag.common.CorpusIds;
import java.util.List;

public interface RetrievalService {

    /** Legacy entry point: the {@link CorpusIds#DEFAULT} corpus, no metadata filter. */
    default List<RetrievedChunk> retrieve(String query, int topK, double minScore) {
        return retrieve(query, topK, minScore, CorpusIds.DEFAULT, FilterSpec.none());
    }

    /**
     * Retrieves from the given corpus, optionally narrowed by a Qdrant payload filter. {@code
     * corpusId} selects the per-corpus collection (default stays the Quarkus measurement
     * collection); {@code filter} is exact-match metadata filtering applied server-side.
     */
    List<RetrievedChunk> retrieve(
            String query, int topK, double minScore, String corpusId, FilterSpec filter);
}
