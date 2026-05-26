# ADR-007 — VectorStore Abstraction: Spring AI over Raw Qdrant Client

**Status:** Accepted  
**Date:** Day 2

## Context

The ingestion pipeline must write embedded chunks to Qdrant. Two options exist:
- Use the raw `io.qdrant:client` Java SDK directly for both reads and writes.
- Use Spring AI's `VectorStore` abstraction (`QdrantVectorStore`) for writes, reserving the raw client for read-side-only queries if needed.

## Decision

All vector writes go through Spring AI `VectorStore.add()`. The raw `io.qdrant:client` is kept on the classpath and used **only** for the existence check (`EmbeddingService.exists()`) where Spring AI offers no direct point-ID lookup API.

## Consequences

- Embedding and upsert are a single atomic operation inside `VectorStore.add()` — no risk of embedding without writing.
- Spring AI's `QdrantVectorStore` handles `initialize-schema`, collection creation, and dim-matching internally.
- The raw Qdrant client is read-side only today. The depth demonstration for ADR-005 lives in the MCP layer (bare SDK), not here.
- If Spring AI's Qdrant integration falls behind the Qdrant API surface, the read-side raw client path is already wired and can absorb the advanced queries (Day 6 multi-hop).
