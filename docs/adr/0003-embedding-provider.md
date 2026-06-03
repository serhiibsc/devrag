# ADR-003 — Embedding Provider: OpenAI primary, Ollama all-minilm local

**Status:** Accepted

## Context

Need embeddings for the vector store. Two environments: cloud (fast, cheap, hosted) and local (no API cost, offline-capable).

## Decision

- **Primary (cloud profile):** OpenAI `text-embedding-3-small` (1536 dimensions) — hosted, fast, cost-effective at ~$0.02/1M tokens.
- **Local (local profile):** Ollama `all-minilm` (384 dimensions, sentence-transformers/all-MiniLM-L6-v2) — zero API cost, runs in Docker. Officially in Ollama's library, so `docker compose up -d` auto-pulls it via `ollama-init`. (Originally specified as `bge-small-en-v1.5` but that identifier is HuggingFace-only and hangs `ollama pull` — swapped to `all-minilm` at the same 384d so the collection stays compatible.)

Domain code references only `org.springframework.ai.embedding.EmbeddingModel` — never the concrete `OpenAiEmbeddingModel` or `OllamaEmbeddingModel`. Spring profile activates the right auto-configuration bean.

Qdrant collections are namespaced by provider because vector dimensions are collection-locked:
- `devrag_oai_1536` — OpenAI 1536-dim
- `devrag_bge_384` — Ollama 384-dim (name retained for stability after the model swap; see Decision note)

## Consequences

- Switching providers requires re-ingesting into the matching collection (not a hot-swap at query time).
- The `EmbeddingModel` interface abstraction is an architectural invariant — enforced in code review.
- 1536-dim vs 384-dim trade-off: OpenAI has higher retrieval quality; `all-minilm` is sufficient for local dev.
