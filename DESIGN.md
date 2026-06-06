# DevRAG — Design Document

## 1. Module boundaries

_TBD — populated after day 1 Modulith verification._

## 2. Query routing

_TBD day 5._

## 3. Multi-hop retrieval

_TBD day 6._

## 4. MCP transport deep-dive (ADR-005 + ADR-012)

### Transport profiles

| Profile | Transport | Web server | Banner | Logging | Use |
|---|---|---|---|---|---|
| `mcp-stdio` | JSON-RPC over stdin/stdout | none | off | stderr only | Claude Desktop subprocess |
| `mcp-http` | Streamable HTTP | servlet (alongside REST) | default | default | Remote clients, CI smoke test |

Profiles are mutually exclusive. Compose with environment profiles:
`--spring.profiles.active=local,mcp-stdio` or `cloud,mcp-http`.

### Tool catalog

| Tool | Return shape | Rationale | Registration path |
|---|---|---|---|
| `answer_question` | Markdown (`answer + [1][2] refs + Sources:` footer) | Consumer is Claude Desktop / human; markdown renders natively | Spring AI starter `@McpTool` discovery |
| `search_docs` | JSON array of `{title, snippet, url, score, chunk_id}` | Consumer is Day 6 multi-hop agent loop; parses programmatically | Bare `io.modelcontextprotocol:mcp` registered on starter's `McpSyncServer` bean |

### Stateless enforcement

`@Qualifier("mcpStateless")` `ChatClient` bean is constructed without
`MessageChatMemoryAdvisor`. Tool methods in `com.devrag.api.mcp.*` inject this
qualifier exclusively. The default `ChatClient` (with memory) remains the
REST path's dependency.

The MCP host (Claude Desktop) owns the conversation thread — server-side
memory in tools would create conflicting state and double-billed turns.

**Day 4 current state.** REST memory (ADR-004) is not yet implemented; `RagService` is implicitly stateless. `answer_question` therefore delegates to `RagService` directly rather than injecting `mcpStateless` ChatClient. The `mcpStateless` bean exists as a forward contract — wired at Day 7 when REST memory lands and `RagService` is parameterized on the client.

### MDC correlation ID

| Path | Source |
|---|---|
| REST | `CorrelationIdFilter` (HTTP header `X-Correlation-Id` or generated) |
| MCP `@McpTool` (starter) | `_meta.correlationId` via `McpMeta` parameter; else generated UUID |
| MCP bare-SDK tool | `_meta.correlationId` via `CallToolRequest.meta()`; else generated UUID |

Verified Day 4: M7 surfaces `_meta` to `@McpTool` methods via the `McpMeta`
parameter, so both paths read `_meta.correlationId` natively — no asymmetry;
UUID is the fallback only when the client omits the field. The shared
`McpCorrelation` helper applies the read-or-generate + MDC try/finally
identically for both tools.

### stdio logging discipline

Stdio MCP protocol claims stdout for JSON-RPC framing. A single rogue line
breaks the session.

Enforcement under `mcp-stdio` profile:
- `spring.main.banner-mode: off`
- Logback `<springProfile name="mcp-stdio">` block: root appender = stderr only
- Lint: `grep -r 'System.out' src/` in CI step (fails build if any match)

### What the starter abstracts vs what bare-SDK exposes

The bare-SDK `search_docs` registration in
`com.devrag.api.mcp.BareMcpToolRegistrar` makes the comparison concrete.

| Concern | Starter (`@McpTool`) | Bare SDK |
|---|---|---|
| Tool discovery | Classpath scan for `@McpTool` | Manual `server.addTool(tool, handler)` |
| Input schema | Generated from method parameter types via Jackson | Hand-built `Tool` with JSON Schema |
| Arg deserialization | Done by starter, POJO arrives | `ObjectMapper.convertValue(args, ArgsClass.class)` |
| Return serialization | Done by starter, Java return → MCP content | Build `CallToolResult` with `TextContent` blocks |
| Lifecycle | `McpSyncServer` bean managed by autoconfig | Reuses bean; tool registration in `@PostConstruct` / `ApplicationRunner` |
| Request context (`_meta`) | Surfaced via `McpMeta` parameter (verified Day 4) | Full access via `CallToolRequest.meta()` |

Conclusion: the starter is the right default. Bare-SDK demonstrates the
protocol surface area; reach for it only when the starter cannot express
what you need (e.g., dynamic tool registration, custom JSON Schema).

### Future work
- MCP `resource` content block per chunk in `search_docs` if Day 6 multi-hop benefits from URI-addressable retrieval (defer).

## 5. Ingestion pipeline

### Document metadata schema

Every chunk stored in Qdrant is a `org.springframework.ai.document.Document` whose `metadata` map
contains the following keys:

| Key | Type | Example | Description |
|---|---|---|---|
| `chunk_id` | `String` (UUID) | `"3fa85f64-..."` | SHA-256(filePath + ":" + chunkIndex) truncated to 128 bits; used as the Qdrant point ID |
| `file_path` | `String` | `"quarkus-config-reference.adoc"` | Relative path within `docs/src/main/asciidoc/` |
| `source` | `String` (URL) | `"https://github.com/quarkusio/quarkus/blob/3.36.0/docs/src/main/asciidoc/quarkus-config-reference.adoc"` | Canonical GitHub URL for citation |
| `title` | `String` | `"Quarkus Configuration Reference"` | First `= ` heading in the .adoc file |
| `quarkus_ref` | `String` | `"3.36.0"` | Git tag of the corpus snapshot |
| `chunk_index` | `Integer` | `0` | 0-based position of this chunk within its source file |
| `sensitivity` | `String` (`high`\|`low`) | `"low"` | Sensitivity tier of the source chunk: a security boundary (gates what may be surfaced) **and** a Qdrant payload-filter input (ADR-017). The Quarkus corpus is uniformly `low`. |

The `Document.id` field is always equal to `chunk_id`. The Qdrant point ID is set to this value
by Spring AI's `QdrantVectorStore`, making re-runs idempotent (ADR-008).

### Pipeline flow

```
CorpusSource.load()              — pluggable head (ADR-017; impl #1 = QuarkusAsciiDocCorpusSource)
  └ QuarkusDocsCloner.fetch()    — impl #1: sparse git clone at quarkus_ref tag
    → CorpusFilter.findFiles()   — impl #1: walks docs dir, excludes _* fragments
    → AsciiDocLoader.load()      — impl #1: asciidoctorj UNSAFE mode, resolves include::, strips HTML
                                   ⇒ RawCorpusDocument (text + source metadata, incl. sensitivity=low)
  → Chunker.chunk()              — RawCorpusDocument → Document; TokenTextSplitter(800t / 100c),
                                   propagates source metadata + stamps chunk_id / chunk_index
  → [ingest.async=false]  ChunkProcessor.process()
      → EmbeddingService.exists()   — raw Qdrant client ID lookup (ADR-007 read-side)
      → EmbeddingService.executeWithResilience()
          → VectorStoreWriter.write()  — VectorStore.add() → embed + upsert
  → [ingest.async=true]   ChunkProducer.send()  →  quarkus.docs.chunks  →  ChunkConsumer
      → same ChunkProcessor.process() path
```

### Resilience4j configuration (EmbeddingService)

| Setting | Value |
|---|---|
| Rate limiter | 20 permits / 1 s, 30 s timeout |
| Retry | 3 attempts, 2 s fixed wait |
| Scope | Wraps `VectorStore.add()` (embed + write as a unit) |

### CorpusSource seam (ADR-017)

The ingestion head is pluggable behind a `CorpusSource` loader abstraction in
`com.devrag.ingestion`. A `CorpusSource` yields raw corpus documents (source text + metadata —
source id, URL/section where applicable, `sensitivity`); everything downstream — chunking,
deterministic chunk IDs (ADR-008), Resilience4j embedding, `VectorStore.add()` (ADR-007) — is
corpus-agnostic and shared. One pipeline, swappable head: the `QuarkusDocsCloner → CorpusFilter →
AsciiDocLoader` chain above is impl #1's internals.

| Impl | Corpus | Profile | Embeddings | Notes |
|---|---|---|---|---|
| #1 Quarkus AsciiDoc loader | Quarkus docs | any | per profile (OpenAI / Ollama) | asciidoctorj → Jsoup (ADR-002); the measurement corpus (§8) |
| #2 Notion-export loader | personal knowledge base (generic) | `local` only | local Ollama all-minilm (384-dim) at index time | local-only; never committed/deployed; built Day 12 (§9) |

### Collection namespacing (per corpus + dim)

Qdrant collections are namespaced by **corpus AND embedding dim** — dims are collection-locked
(ADR-003), and corpus identity is part of the collection key so the two corpora never bleed
across the store (a hard isolation boundary, not a soft payload tag).

| Corpus | Embedding | Collection |
|---|---|---|
| Quarkus | OpenAI 1536d | `devrag_oai_1536` |
| Quarkus | all-minilm 384d | `devrag_bge_384` (name kept for stability, ADR-003) |
| personal | local Ollama all-minilm, 384d | `devrag_self_384` (local only — never provisioned in cloud) |

## 5b. RAG patterns considered

### HyDE (Hypothetical Document Embeddings)
HyDE generates a hypothetical answer to the query, embeds that answer, and retrieves against it rather than the raw query. This improves recall when the query vocabulary differs from the corpus vocabulary. Deferred: adds a full LLM round-trip before retrieval, doubling latency; the gain is measurable only on queries where terminology mismatch is the bottleneck, which requires an evaluation harness we do not have by Day 3.

### CRAG (Corrective RAG)
CRAG scores retrieved documents for relevance and, when all documents score below a threshold, falls back to a web search or signals that the query is unanswerable. Deferred: requires a lightweight relevance classifier (second LLM or cross-encoder) and adds a conditional branch that complicates the request path; the Day 3 baseline already has a similarity threshold to filter low-confidence chunks, which handles most failure cases at lower cost.

### GraphRAG
GraphRAG builds an entity–relationship graph over the corpus and retrieves via graph traversal rather than (or alongside) vector search. Deferred: building and maintaining the graph requires a heavy pre-processing step (NER, co-reference resolution) that is disproportionate to the 9-day timeline and a single-user tool; the Quarkus docs corpus is well-structured and concept density is high enough that dense retrieval alone is sufficient.

### Self-RAG
Self-RAG uses a fine-tuned model that decides whether to retrieve at all, and critiques its own output to determine if another retrieval pass is needed. Deferred: requires a specially fine-tuned model that is not available as an off-the-shelf Anthropic endpoint; the Day 5 query router provides a simpler "broad vs specific" routing that achieves the skip-retrieval effect for clearly factual in-context queries without model fine-tuning.

### Long-context "no-RAG"
With a large enough context window (Claude 3.5+ supports 200 k tokens), the entire Quarkus doc corpus could be stuffed into one request, eliminating retrieval entirely. Deferred: the corpus is ~50 MB of text far exceeding the effective context limit for quality reasoning; cost per request would be prohibitive for a demo tool; chunked retrieval also enables precise citation links, which is a first-class UX requirement in ADR-009.

Day 5 router and Day 6 multi-hop are incremental agentic upgrades on top of this baseline.

## 6. Streaming architecture

_TBD day 7 — SseEmitter token streaming, React SSE consumer._

## 7. Deployment topology

_TBD day 11 — two Cloud Run services, CORS wiring, Secret Manager, Memorystore + Serverless VPC Access connector._

## 8. Evaluation harness (ADR-018)

Quarkus AsciiDoc is the **measurement corpus**: the eval lab quantifies retrieval and answer
quality across the Day 5–7 toggles rather than asserting they help. The harness drives the
existing `/api/query` path under varied config and scores the results — it does **not** change
the pipeline (ADR-011).

### Golden-set schema (`docs/eval/questions.yaml`)

| Field | Required | Description |
|---|---|---|
| `question` | yes | Natural-language Quarkus question |
| `goldenSourceIds` | yes | Source/chunk IDs that should be retrieved — drives Recall@K, MRR |
| `goldenAnswer` | no (~8 Qs) | Reference answer — drives faithfulness + answer-relevance where present |

Optional `goldenAnswer` lets source-id-only questions bulk-add later with no schema rework.

### Evaluators (native Spring AI — no external/Python frameworks)

| Evaluator | Measures | Checker model |
|---|---|---|
| `RelevancyEvaluator` | answer relevance to the question | Haiku (default); Bespoke Minicheck optional |
| `FactCheckingEvaluator` | groundedness / hallucination vs retrieved context | Haiku (default); Bespoke Minicheck optional |

### Metric set

| Metric | Source | Stage |
|---|---|---|
| Recall@K | retrieved IDs vs `goldenSourceIds` | Day 9 |
| MRR | rank of first golden hit | Day 9 |
| latency | query-path Micrometer timers (`retrievalMs` / `llmMs`) | Day 9 |
| token cost | `tokens` timer/counter | Day 9 |
| faithfulness | `FactCheckingEvaluator` | Day 10 |
| answer-relevance | `RelevancyEvaluator` | Day 10 |

The query-path Micrometer timers (`retrievalMs` / `llmMs` / `tokens`) are introduced here,
closing the per-request metric deferrals carried since ADR-011/013/014/015.

### Variant / ablation matrix

Reuses existing config toggles — each cell is the same pipeline under different config, no new
branches in the production path.

| Axis | Values | Toggle |
|---|---|---|
| router | on / off | `app.rag.router.enabled` (ADR-013) |
| multi-hop | on / off | `app.rag.multihop.enabled` (ADR-014) |
| topK | 3 / 5 / 10 | per-call topK (ADR-013) |
| embedding model | OpenAI-1536 / all-minilm-384 | embedding provider profile (ADR-003) |

### Results artifact

Each run writes `docs/experiments/results-<YYYY-MM-DD>.md`: a metrics table per variant + a short
"what I found" narrative. The date is part of the filename (passed in, so runs are reproducible).

## 9. Corpus pluggability & the two-artifact model (ADR-017)

The `CorpusSource` seam (§5) lets **one codebase** serve two artifacts from different corpora +
profiles — not a fork. The personal corpus is documented here **only architecturally** (the
privacy machinery, not its contents).

| Artifact | Corpus | Repo / deploy | Embeddings | Visibility |
|---|---|---|---|---|
| DevRAG-public | Quarkus AsciiDoc (measurement corpus) | public repo, Cloud Run, Loom | OpenAI 1536 (cloud) / all-minilm 384 (local) | fully public |
| DevRAG-personal | private knowledge base (generic) | local-only — never committed, deployed, or in the Loom | local Ollama all-minilm, 384-dim, at index time | local only |

The split is enforced by configuration/profile + `.gitignore` + deploy scope, not by code.

### Privacy / local-first posture

- **Local embeddings at index time** — the personal corpus is embedded with local Ollama
  all-minilm (384-dim), so source text never leaves the machine during ingestion (ADR-003
  swappable `EmbeddingModel`). The personal corpus trades embedding strength for privacy
  (local-first) and leans on D2 metadata filtering — and parked-D3 hybrid search — rather than a
  larger or cloud embedder.
- **Hard collection isolation** — `devrag_self_384` is never provisioned in cloud (§5
  namespacing); a query targets exactly one corpus.
- **`sensitivity: high|low`** — every chunk is tagged; the tag is a security boundary (gates
  surfacing) and a retrieval-filter input.
- **surface-and-cite** — sensitive content is answered by returning retrieved text + server-
  hydrated citations (ADR-009), never editorialized or diagnosed.
- **D3 parked** — a fully-private *local chat LLM* for generation is parked; Day 12 keeps
  generation as-is and only index-time embeddings are local. Also parked: hybrid vector+BM25,
  cross-source loaders, high-sensitivity longitudinal corpus.

### MCP-over-personal

MCP tools can target the personal collection (`local` profile only); multi-hop (ADR-014) works
over it unchanged. MCP statelessness (ADR-004; invariants 1/7) is preserved — pointing a
stateless tool at a different collection changes the **data source**, not the contract.

### D2 — metadata-filtered retrieval (temporal + sensitivity)

The retriever gains Qdrant **native payload filtering** exposed through the `DocumentRetriever`:
date-range (temporal) + `sensitivity`. It rides the existing routing seam — the filter is a
retrieve-time parameter on `Query.context()` (ADR-013), read by the inner retriever and applied
as a Qdrant filter; multi-hop sub-queries inherit it unchanged. The `sensitivity` schema lands
Day 8; the date-range filter lands Day 12. The `retrieval` module owns the filter (invariant 15).
