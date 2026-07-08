package com.devrag.retrieval;

import java.util.List;

public interface RetrievalService {

    /**
     * Retrieves from the given corpus, optionally narrowed by a Qdrant payload filter. {@code
     * corpusId} selects the per-corpus collection (default stays the Quarkus measurement
     * collection); {@code filter} is exact-match metadata filtering applied server-side.
     */
    List<RetrievedChunk> retrieve(
            String query, int topK, double minScore, String corpusId, FilterSpec filter);
}
