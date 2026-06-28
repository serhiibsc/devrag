# DevRAG — Product one-pager

## What it is

DevRAG is a production-quality Java/Spring RAG system over the Quarkus documentation (the real
AsciiDoc corpus from the `quarkusio/quarkus` repo). It exists to prove LLM **integration**, not just
usage: an agent layer (broad-vs-specific query router, multi-hop retrieval, source-aware synthesis
with server-hydrated citations) wrapped in Spring Modulith module boundaries, exposed both as a REST
+ streaming chat UI and as an MCP server, and deployed on GCP Cloud Run. The same engine is built as
a measurement instrument — an ablation lab that quantifies every retrieval toggle rather than
asserting it.

## Differentiation

- **Measurable, tunable retrieval (the headline).** A built-in ablation harness turns retrieval into
  numbers. The finding: the **free, fully-local** all-minilm-384 @ 128-token chunks beat
  OpenAI-1536 @ 800 on this corpus — Recall@10 **0.913 vs 0.848**, MRR **0.816 vs 0.739**, at lower
  p50 latency and ~3× cheaper — once two OpenAI-shaped constants (similarity threshold, chunk size)
  were tuned per model and each model was measured as it is actually deployable.
- **Local-first / private corpus option.** A second corpus runs local-only with on-device Ollama
  embeddings and `sensitivity: high|low` tags, so private text never leaves the machine at index
  time (ADR-017).
- **MCP-exposed tools.** The same retrieval/answer capability is a tool surface for Claude Desktop,
  Cursor, and Claude.ai over both stdio and Streamable HTTP (ADR-005/012).
- **Unified cross-source retrieval.** A pluggable `CorpusSource` seam (Quarkus AsciiDoc + a
  Notion-export loader) with metadata-filtered (date-range + sensitivity) retrieval (ADR-017).
- **Agentic multi-hop.** Query decomposition → parallel sub-query retrieval → RRF fusion, behind a
  single bypassable toggle (ADR-014).

## Features to present

- **Query router** — broad-vs-specific classification → adaptive topK (ADR-013).
- **Multi-hop RRF** — decompose → parallel retrieve → reciprocal-rank fusion (ADR-014).
- **Streaming + citations** — SSE token stream with inline, server-hydrated source citations
  (ADR-015 / ADR-009).
- **MCP server** — `answer_question` + `search_docs` over stdio and HTTP (ADR-005/012).
- **Durable chat memory** — Redis-backed on cloud, in-memory locally, window + TTL eviction
  (ADR-016).
- **Pluggable corpus + sensitivity tags** — `CorpusSource` abstraction, per-corpus collections
  (ADR-017).
- **Eval harness** — Recall@K, MRR, faithfulness, relevance, reference-based correctness over a
  golden set + ablation sweep (ADR-018).

## Demo flow (90-second Loom outline)

1. **0:00–0:10 — Framing.** One line: a Java/Spring RAG system over real Quarkus docs that proves LLM
   integration, not just usage.
2. **0:10–0:30 — Ask in the chat UI.** A specific question; tokens stream in, with an inline Sources
   footer citing the exact Quarkus GitHub pages (server-hydrated, never model-invented).
3. **0:30–0:50 — Compositional question.** A two-concept query triggers multi-hop decomposition →
   fused sources; routing/multi-hop visible in the response metadata.
4. **0:50–1:05 — Same tools over MCP.** Claude Desktop calls `answer_question` / `search_docs` — the
   server is a tool surface, not just a web app.
5. **1:05–1:25 — The ablation table.** The headline finding: the free local stack matches/beats the
   paid one on Recall/MRR/latency/cost when each is measured as deployable.
6. **1:25–1:30 — Close.** Live on Cloud Run; link to the public repo + results table.
