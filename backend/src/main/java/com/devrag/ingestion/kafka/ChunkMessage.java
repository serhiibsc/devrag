package com.devrag.ingestion.kafka;

import java.util.Map;

/** Kafka transport DTO. Not a domain type — reconstructed into Document on consumer side. */
public record ChunkMessage(String id, String text, Map<String, Object> metadata) {}
