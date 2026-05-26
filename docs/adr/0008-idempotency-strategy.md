# ADR-008 — Idempotency Strategy: Deterministic IDs + Qdrant Pre-Check

**Status:** Accepted  
**Date:** Day 2

## Context

The async ingestion path uses at-least-once Kafka delivery. A re-run of the producer (re-ingest) or a consumer retry after partial failure must not double-embed chunks, which would waste OpenAI API budget and pollute the vector index with duplicates.

## Decision

Three-layer idempotency:

1. **Deterministic point ID** — `chunk_id = SHA-256(file_path + ":" + chunk_index)` truncated to 128 bits, formatted as UUID. The same source file at the same position always produces the same ID across runs.
2. **Qdrant pre-check** — `EmbeddingService.exists(chunkId)` calls `QdrantClient.retrieveAsync()` with the point ID before embedding. If the point already exists, embedding is skipped entirely.
3. **Kafka `enable.idempotence=true` + `acks=all`** — prevents duplicate messages from producer retries at the broker level.

The combination achieves effectively exactly-once semantics:
- Producer retry → deduplicated by Kafka idempotence
- Consumer retry (Resilience4j) → deduplicated by Qdrant pre-check before embedding call
- Full re-run → deduplicated by Qdrant pre-check (chunk already in index)

## Consequences

- Re-runs are cheap: a full re-ingest over an already-indexed corpus costs only the Qdrant point-lookup network round-trips (no OpenAI calls).
- The Qdrant pre-check adds one gRPC call per chunk on re-runs. With ~5000 chunks this is negligible.
- `Document.id` equals `chunk_id` equals the Qdrant point ID — a single identifier flows through the entire pipeline, making debugging straightforward.
- Qdrant upsert semantics mean a re-embedded chunk (if pre-check is bypassed) overwrites cleanly rather than duplicating.

+ ## Amendment 2026-05-25
+ Switched from SHA-256-based IDs to JDK's UUID v3 (MD5) during Day 2 implementation.
+ Rationale: (a) Qdrant point IDs require UUID format — SHA-256 needed extra encoding/truncation;
+            (b) JDK-native, drops custom hashing code;
+            (c) collision resistance ample for ~10k-chunk corpus.
+ Cryptographic strength is not a requirement for ID generation.