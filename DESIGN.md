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

The `Document.id` field is always equal to `chunk_id`. The Qdrant point ID is set to this value
by Spring AI's `QdrantVectorStore`, making re-runs idempotent (ADR-008).

### Pipeline flow

```
QuarkusDocsCloner.fetch()        — sparse git clone at quarkus_ref tag
  → CorpusFilter.findFiles()     — walks docs dir, excludes _* fragments
  → AsciiDocLoader.load()        — asciidoctorj UNSAFE mode, resolves include::, strips HTML
  → Chunker.chunk()              — TokenTextSplitter(800t / 100c), stamps metadata + deterministic ID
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

_TBD day 9 — two Cloud Run services, CORS wiring, Secret Manager._
