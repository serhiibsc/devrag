# ADR-003 — Embedding Provider: OpenAI primary, Ollama bge-small local

**Status:** Accepted

## Context

Need embeddings for the vector store. Two environments: cloud (fast, cheap, hosted) and local (no API cost, offline-capable).

## Decision

- **Primary (cloud profile):** OpenAI `text-embedding-3-small` (1536 dimensions) — hosted, fast, cost-effective at ~$0.02/1M tokens.
- **Local (local profile):** Ollama `bge-small-en-v1.5` (384 dimensions) — zero API cost, runs in Docker.

Domain code references only `org.springframework.ai.embedding.EmbeddingModel` — never the concrete `OpenAiEmbeddingModel` or `OllamaEmbeddingModel`. Spring profile activates the right auto-configuration bean.

Qdrant collections are namespaced by provider because vector dimensions are collection-locked:
- `devrag_oai_1536` — OpenAI 1536-dim
- `devrag_bge_384` — Ollama 384-dim

## Consequences

- Switching providers requires re-ingesting into the matching collection (not a hot-swap at query time).
- The `EmbeddingModel` interface abstraction is an architectural invariant — enforced in code review.
- 1536-dim vs 384-dim trade-off: OpenAI has higher retrieval quality; bge-small is sufficient for local dev.
