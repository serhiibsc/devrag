# Retrieval and Embeddings

_Consolidates ADR-003 (embedding-provider) + ADR-007 (vectorstore-abstraction) + ADR-010 (retrieval-module-boundary)._

## ADR-003 — Embedding Provider: OpenAI primary, Ollama all-minilm local

**Status:** Accepted

**Context.** Need embeddings for the vector store across two environments: cloud (fast, cheap, hosted) and local (no API cost, offline-capable).

**Decision.**
- **Primary (cloud profile):** OpenAI `text-embedding-3-small` (1536 dimensions) — hosted, fast, ~$0.02/1M tokens.
- **Local (local profile):** Ollama `all-minilm` (384 dimensions, sentence-transformers/all-MiniLM-L6-v2) — zero API cost, runs in Docker; officially in Ollama's library, so `docker compose up -d` auto-pulls via `ollama-init`. (Originally `bge-small-en-v1.5`, but that identifier is HuggingFace-only and hangs `ollama pull` — swapped to `all-minilm` at the same 384d so the collection stays compatible.)

Domain code references only `org.springframework.ai.embedding.EmbeddingModel` — never the concrete `OpenAiEmbeddingModel` or `OllamaEmbeddingModel`. Spring profile activates the right auto-configuration bean.

Qdrant collections are namespaced by provider because vector dimensions are collection-locked:
- `devrag_oai_1536` — OpenAI 1536-dim
- `devrag_bge_384` — Ollama 384-dim (name retained for stability after the model swap)

**Consequences.**
- Switching providers requires re-ingesting into the matching collection (not a hot-swap at query time).
- The `EmbeddingModel` interface abstraction is an architectural invariant — enforced in code review.
- 1536-dim vs 384-dim trade-off: OpenAI has higher retrieval quality; `all-minilm` is sufficient for local dev.

## ADR-007 — VectorStore Abstraction: Spring AI over Raw Qdrant Client

**Status:** Accepted (Day 2)

**Context.** The ingestion pipeline must write embedded chunks to Qdrant. Two options: the raw `io.qdrant:client` SDK for both reads and writes, or Spring AI's `VectorStore` (`QdrantVectorStore`) for writes with the raw client reserved for read-side-only queries.

**Decision.** All vector writes go through Spring AI `VectorStore.add()`. The raw `io.qdrant:client` stays on the classpath and is used **only** for the existence check (`EmbeddingService.exists()`), where Spring AI offers no direct point-ID lookup API.

**Consequences.**
- Embedding and upsert are a single atomic operation inside `VectorStore.add()` — no risk of embedding without writing.
- Spring AI's `QdrantVectorStore` handles `initialize-schema`, collection creation, and dim-matching internally.
- The raw Qdrant client is read-side only today; the ADR-005 depth demonstration lives in the MCP layer, not here.
- If Spring AI's Qdrant integration falls behind the API surface, the read-side raw client path is already wired and can absorb advanced queries (Day 6 multi-hop).

## ADR-010 — Retrieval module boundary

**Status:** Accepted (Day 3)

**Context.** Invariant #15: the `retrieval` module owns all `VectorStore` access. The `agent` module must run RAG without reaching into vector-store internals, and Spring Modulith enforces cross-module access through named-interface packages only.

**Decision.**
- `retrieval` exposes one named interface, `RetrievalService` (`retrieve(query, topK, minScore) → List<RetrievedChunk>`). The `QdrantVectorStore` wiring and every `VectorStore` reference stay package-private in `com.devrag.retrieval.internal`.
- `agent` depends only on `RetrievalService`; it never references `VectorStore` or the Qdrant client.
- The Spring AI `DocumentRetriever` adapter (`RetrievalServiceDocumentRetriever`) lives on the `agent` side (`com.devrag.agent.internal`), translating RAA's `Query` → `RetrievalService.retrieve` → `Document`s. This keeps the retrieval module free of any Spring AI RAG dependency.

**Consequences.**
- Embedding-provider and vector-store swaps (ADR-003 / ADR-007) stay invisible to the agent.
- `RetrievedChunk` (id, text, metadata, score) is the retrieval module's public DTO; the agent maps it to `org.springframework.ai.document.Document` for RAA (invariant #8).
