# ADR-010 — Retrieval module boundary

**Status:** Accepted
**Date:** Day 3

## Context
Invariant #15: the `retrieval` module owns all `VectorStore` access. The `agent` module
must run RAG without reaching into vector-store internals, and Spring Modulith enforces
cross-module access through named-interface packages only.

## Decision
- `retrieval` exposes one named interface, `RetrievalService`
  (`retrieve(query, topK, minScore) → List<RetrievedChunk>`). The `QdrantVectorStore`
  wiring and every `VectorStore` reference stay package-private in
  `com.devrag.retrieval.internal`.
- `agent` depends only on `RetrievalService`; it never references `VectorStore` or the
  Qdrant client.
- The Spring AI `DocumentRetriever` adapter (`RetrievalServiceDocumentRetriever`) lives on
  the `agent` side (`com.devrag.agent.internal`), translating RAA's `Query` →
  `RetrievalService.retrieve` → `Document`s. This keeps the retrieval module free of any
  Spring AI RAG dependency.

## Consequences
- Embedding-provider and vector-store swaps (ADR-003 / ADR-007) stay invisible to the agent.
- `RetrievedChunk` (id, text, metadata, score) is the retrieval module's public DTO; the
  agent maps it to `org.springframework.ai.document.Document` for RAA (invariant #8).
