package com.devrag.retrieval;

import java.util.List;

public interface RetrievalService {

    List<RetrievedChunk> retrieve(String query, int topK, double minScore);
}
