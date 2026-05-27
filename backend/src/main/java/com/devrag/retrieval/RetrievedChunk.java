package com.devrag.retrieval;

import java.util.Map;

public record RetrievedChunk(String id, String text, Map<String, Object> metadata, double score) {}
