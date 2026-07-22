# DevRAG — Design Document

## 1. Module boundaries

Six Spring Modulith modules under `com.devrag`. Each declares its dependencies via
`@ApplicationModule(allowedDependencies = …)` on its `package-info.java`; `ModularityTest`
(`ApplicationModules.of(DevRagApplication.class).verify()`) fails the build on any cross-module
access that does not go through a named-interface package (invariant #3).

| Module | `allowedDependencies` | Responsibility |
|---|---|---|
| `common` | — (base leaf) | Shared DTOs (`QueryRequest` / `QueryResponse` / `Citation` / `ResponseMetadata` / `MultihopMetadata`), the `Mdc` and `LlmModels` constant holders, exception types. Exposes two byte-identity named interfaces reused by ingest **and** eval — `sparse` (the hybrid sparse-vector encoder) and `tei` (the Folger TEI play walker) — so both sides produce identical bytes. The thin leaf every module may depend on. |
| `retrieval` | `common` | All `VectorStore` queries, reranking, citation assembly, and metadata-filtered retrieval (date-range + `sensitivity` Qdrant payload filtering, ADR-017). Owns **every** `VectorStore` reference (invariant #15); exposes the `RetrievalService` named interface. |
| `ingestion` | `common`, `common :: sparse`, `common :: tei` | AsciiDoc loaders, chunkers, embedding pipeline, Kafka producer/consumer. Internal sub-packages: `git`, `parse`, `chunk`, `kafka`, `embed`, `write`. Hosts the `CorpusSource` loader seam (ADR-017: Quarkus AsciiDoc = impl #1, Folger TEI = impl #2); the TEI parser reads through the shared `common :: tei` walker so ingest and eval extract identical speech text. |
| `agent` | `retrieval`, `common` | Query router, multi-hop retrieval + RRF fusion, source-aware synthesis with citations. Owns Spring AI's `DocumentRetriever` adapter (over `RetrievalService`); exposes `RagService`, `RoutingKeys`, `MultihopKeys`. |
| `api` | `agent`, `retrieval`, `common` | REST controllers, `SseEmitter` streaming, OpenAPI; MCP tools in the `com.devrag.api.mcp` sub-package (`@McpTool` methods + the bare-SDK registrar). Uses `agent` for `answer_question` (`RagService`) and `retrieval` for the bare-SDK `search_docs`, which intentionally bypasses the agent layer (ADR-012). |
| `eval` | — (open) | Offline measurement harness (ADR-018): golden-set loading, metric computation, `ResultsWriter`, and the `@Profile("eval")` answer-quality judges. Inert in serving. |

Types that cross a module boundary live in that module's named-interface (non-`internal`) package;
`*.internal` packages are module-private and enforced by Modulith. Each module has an `@ModuleTest`
verifying its boundary.

## Architectural invariants (must not violate)

The load-bearing rules of the codebase; several are enforced by tests (`ModularityTest`,
`McpToolArchitectureTest`, `EmbedDimGuard`). Long-form rationale lives in the ADRs (`docs/adr/`).

1. **MCP tools are pure functions of arguments.** No memory advisors on `@McpTool` methods; memory is REST-only.
2. **Embedding provider always swappable.** Domain code references only `EmbeddingModel` — no direct `OpenAiEmbeddingModel`/`OllamaEmbeddingModel` outside config.
3. **Module dependencies enforced by Modulith.** Cross-module access only through named interfaces (`ApplicationModules.verify()` in `@ModuleTest`).
4. **Secrets via env vars only.** `.env.example` committed; `.env` gitignored.
5. **Logging via SLF4J → Logback only.** No `System.out` / `java.util.logging`; JSON appender in production.
6. **Servlet stack only.** No WebFlux; streaming via `SseEmitter`.
7. **No conversational state in the MCP transport layer**, even when Streamable HTTP supports sessions.
8. **Chunks are `org.springframework.ai.document.Document`** — no custom Chunk type; metadata schema lives in `Document.metadata` (§5).
9. **Vector writes go through the `VectorStoreWriter` facade.** Dense corpora write via Spring AI `VectorStore.add()`; **hybrid (`_h`) collections are the one documented exception** (ADR-017 D3) — `ingest.hybrid.enabled=true` routes the same facade to the raw-client named-vector upsert (`HybridUpsertWriter`), with payload byte-parity locked by `PayloadCodec`/`PayloadCodecParityTest`. No other direct `io.qdrant:client` write calls.
10. **Deterministic point IDs.** Skip embedding if Qdrant already holds the ID. Point ID = `UUID.nameUUIDFromBytes((file_path + ":" + chunk_index))` (RFC 4122 v3 / MD5, Qdrant-compatible).
11. **`EmbedDimGuard`** (`@PostConstruct`) asserts `EmbeddingModel.dimensions()` == collection dim (the `_<dim>` name suffix, tolerating the hybrid `_h` suffix after it); boot fails on mismatch. Disable via `ingest.embed-guard.enabled=false` only for DLT testing.
12. **Kafka producer:** `enable.idempotence=true, acks=all`. **Consumer:** `ackMode=MANUAL_IMMEDIATE`, ack after the Qdrant write.
13. **DLT topic name is `{topic}.dlt`** (dot separator) — custom `DeadLetterPublishingRecoverer` destination resolver (Spring's default `-dlt` is wrong).
14. **LLM never returns URLs/sections/metadata** — only text + 0-based source indices; `Citation` records are hydrated server-side from retrieved `Document`s.
15. **`retrieval` owns all `VectorStore` references.** `agent` depends only on `RetrievalService`; Spring AI's `DocumentRetriever` adapter lives in `agent`.
16. **MCP tool classes (`com.devrag.api.mcp.*`) pass the `@Qualifier("mcpStateless")` `ChatClient`** to `RagService.answer(...)`, never the `@Primary` (memory) bean. Enforced by `McpToolArchitectureTest` (ArchUnit).
17. **`mcp-stdio` profile bans stdout output** (`banner-mode=off`, console → stderr). Stdout is reserved for MCP JSON-RPC framing.
18. **`sensitivity`-tagged retrieval.** Every chunk carries `sensitivity: high|low` — a security boundary (gates surfacing) and a Qdrant payload-filter input. Sensitive content is answered `surface-and-cite` only (ADR-009), never editorialized.
19. **Hybrid sparse encoding is deterministic and shared.** Ingest and query both encode through `common.sparse.SparseVectorEncoder` (`Locale.ROOT` lowercase → Unicode letter/digit tokens → FNV-1a 32 over UTF-8 → term frequencies) — byte-identical, pinned by `SparseVectorEncoderTest`. Any change to tokenization/hashing silently zeroes the sparse arm until every `_h` collection is re-ingested. Hybrid scores are RRF ordinals: the cosine `similarity-threshold` never applies to hybrid corpora (top-K cut only).

## 2. Query routing (ADR-013)

Retrieval is query-class-aware: a broad question gets more chunks, a specific one fewer.
Implemented as a **pre-retrieval advisor on the same `ChatClient` chain**, not a fork in
`RagService`.

### The advisor-context seam

`PreRetrievalClassificationAdvisor` (`agent.internal`, `order = -100`) runs *before* RAA
(`order = 0`). In `before()` it resolves a `topK` and writes it into `ChatClientRequest.context()`;
RAA copies that map onto `Query.context()`, and `RetrievalServiceDocumentRetriever.retrieve(Query)`
reads `routing.topK` at retrieve-time — even though it runs on RAA's own `ai-advisor-N` executor
thread. One seam, no request-scoped beans, no thread-locals (all rejected — ADR-013).

### Write-time precedence (three branches)

| Branch | Condition | `routing.source` | Classifier call? |
|---|---|---|---|
| disabled | `app.rag.router.enabled=false` | `default` | no |
| explicit | caller pre-wrote `routing.topK` (REST/MCP `topK`) | `explicit` | no — skipped |
| router | otherwise | `router` | `QueryClassifier` (Haiku via `@Qualifier("classifier")`) → label → `topK` |

The explicit branch lets MCP `answer_question` and REST `/api/query` honor the validated `topK`
(1–50) end-to-end. Defaults `router.top-k.broad=10`, `.specific=3`, base `app.rag.top-k=5` bind
through the constructor-bound `RoutingProperties` record (`@Validated
@ConfigurationProperties("app.rag")`), which replaced four scattered `@Value` injections in
`PreRetrievalPlanner` — the config keys are unchanged.

### Read-time topK, single retriever

`RetrievalServiceDocumentRetriever` stays a singleton with a constructor `defaultTopK`.
`retrieve(Query)` reads `routing.topK`; a missing key or non-`Integer` value falls back to
`defaultTopK` — defensive, never throws. This is the only place `topK` is consulted at read-time.

### Propagation + observability

`Hooks.enableAutomaticContextPropagation()` propagates only keys explicitly registered with
`ContextRegistry`. `DevRagApplication.main()` registers `routing.topK` / `.label` / `.source` so they
survive the Reactor hop onto `ai-advisor-N` and the in-chain retrieval log line carries the decision.
The advisor mirrors the writes to MDC in `before()` and `MDC.remove(...)`s them in `after()` (pooled
Tomcat threads would otherwise leak `routing.*` into the next request). The keys live in the public
`agent.RoutingKeys` named interface — Modulith blocks root-package references to `internal` types.

## 3. Multi-hop retrieval (ADR-014)

Multi-hop retrieval decomposes a compositional query ("configure a datasource *and* use it with
Hibernate Panache") into sub-queries, retrieves each independently, and fuses the ranked lists —
composing on the routing seam (§2) without changing it.

### Wrapper retriever, not an advisor

`MultiQueryDocumentRetriever` (`@Primary`) wraps the single-hop `RetrievalServiceDocumentRetriever` (§2). RAA
still sees a single `DocumentRetriever`; fan-out + fusion are internal to the wrapper. (Re-entering
the advisor chain to fan out fights RAA's single retrieve→augment contract — rejected.)

### Decomposition runs parallel to the router

`PreRetrievalClassificationAdvisor` fires `QueryClassifier.classify` **and**
`QueryDecomposer.decompose` concurrently (`CompletableFuture` on the shared `multihopExecutor`) and
joins both. Decomposition is *not* gated on the broad/specific verdict — a specific query can still be
compositional. The decomposer reuses the same `@Qualifier("classifier")` Haiku client.

### Per-sub topK via the routing channel

Each sub-query retrieves with `app.rag.multihop.per-sub-top-k` (default 5), not the router's
broad/specific `topK`. The wrapper writes that value into each sub-query's `routing.topK` and stamps
`routing.source=multihop-sub`, so the inner retriever's read-time logic (§2) applies **unchanged**
and its log line stays honest (`src=multihop-sub`, not a fake `src=router topK=5`).

### RRF fusion

`RrfFuser.fuse(rankedLists, k, cap)`: `rrfScore = Σ 1/(k + rank_i)` (1-based rank) per document across
the lists it appears in, dedupe by `Document.id` (= `chunk_id`, ADR-008), sort descending, take top
`cap`. `k=60`, `post-fusion-cap=10`, `max-sub-queries=4`. Rank-based (not score-based) fusion is what
lets it merge lists whose similarity scores aren't comparable across sub-queries; a chunk surfaced by
multiple sub-queries rises — the agreement signal a dedupe-only merge would discard.

**Score policy.** `Document.score` keeps the original similarity score (single-hop logging depends on it);
the fused score goes to `metadata.rrf_score` on a **fresh** `Document` with a copied metadata map
(`Document.mutate()` shares the map reference, so an in-place write would leak back into the input).
Citation hydration is unchanged — RAA numbers the fused list `[n]`, `CitationHydrator` maps index →
`fusedDocs.get(n-1)` (ADR-009 holds verbatim).

### Bypass = plain single-hop

`app.rag.multihop.enabled=false`, or a decomposition yielding ≤1 sub-query, delegates straight to the
inner retriever — byte-identical to single-hop retrieval (§2, regression-guarded). Observability:
`agent.MultihopKeys` (`subQueries`, `subQueryCount`, `preFusionCount`, `postFusionCount`) ride the
same `ContextRegistry` seam; the response gains a `metadata.multihop` block (`@JsonInclude(NON_NULL)`,
present only when multi-hop ran). `RagService` reads `.chatClientResponse()` (not `.chatResponse()`)
because the fusion counts live in the post-chain advisor-context map that only the
`ChatClientResponse` wrapper exposes.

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
| `search_docs` | JSON array of `{title, snippet, url, score, chunk_id}` | Consumer is the multi-hop agent loop; parses programmatically | Bare `io.modelcontextprotocol:mcp` registered on starter's `McpSyncServer` bean |

### Stateless enforcement

`@Qualifier("mcpStateless")` `ChatClient` bean is constructed without
`MessageChatMemoryAdvisor`. Tool methods in `com.devrag.api.mcp.*` inject this
qualifier exclusively. The default `ChatClient` (with memory) remains the
REST path's dependency.

The MCP host (Claude Desktop) owns the conversation thread — server-side
memory in tools would create conflicting state and double-billed turns.

REST memory is opt-in per call (ADR-004/016, §6). MCP tools inject the `mcpStateless` client and pass it to `RagService.answer(...)`, so a tool call never carries conversational state — enforced by `McpToolArchitectureTest` (invariant #16).

### MDC correlation ID

| Path | Source |
|---|---|
| REST | `CorrelationIdFilter` (HTTP header `X-Correlation-Id` or generated) |
| MCP `@McpTool` (starter) | `_meta.correlationId` via `McpMeta` parameter; else generated UUID |
| MCP bare-SDK tool | `_meta.correlationId` via `CallToolRequest.meta()`; else generated UUID |

Verified: M7 surfaces `_meta` to `@McpTool` methods via the `McpMeta`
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
| Request context (`_meta`) | Surfaced via `McpMeta` parameter (verified) | Full access via `CallToolRequest.meta()` |

Conclusion: the starter is the right default. Bare-SDK demonstrates the
protocol surface area; reach for it only when the starter cannot express
what you need (e.g., dynamic tool registration, custom JSON Schema).

### Future work
- MCP `resource` content block per chunk in `search_docs` if multi-hop benefits from URI-addressable retrieval (defer).

## 5. Ingestion pipeline

### Document metadata schema

Every chunk stored in Qdrant is a `org.springframework.ai.document.Document` whose `metadata` map
contains the following keys:

| Key | Type | Example | Description |
|---|---|---|---|
| `chunk_id` | `String` (UUID) | `"3fa85f64-..."` | SHA-256(filePath + ":" + chunkIndex) truncated to 128 bits; used as the Qdrant point ID |
| `file_path` | `String` | `"quarkus-config-reference.adoc"` | Relative path within `docs/src/main/asciidoc/` |
| `source` | `String` (URL) | `"https://github.com/quarkusio/quarkus/blob/3.36.0/docs/src/main/asciidoc/security-cors.adoc#when-to-accept-all-origins"` | Canonical GitHub URL for citation. Carries a `#<section_anchor>` fragment for chunks inside a heading (Part B); the preamble chunk keeps the bare file URL. |
| `section_anchor` | `String` (optional) | `"when-to-accept-all-origins"` | GitHub heading-anchor slug of the section this chunk came from; absent on the anchorless preamble. Computed from the AsciiDoc AST (`AsciiDocLoader` → `GithubAnchor.slug`); drives the per-section `source` deep-link. |
| `title` | `String` | `"Quarkus Configuration Reference"` | First `= ` heading in the .adoc file |
| `quarkus_ref` | `String` | `"3.36.0"` | Git tag of the corpus snapshot |
| `chunk_index` | `Integer` | `0` | 0-based position within the source file — **file-global**, counted across sections, so the point ID stays unique and the eval golden set keeps matching on `file_path` (Part B). |
| `sensitivity` | `String` (`high`\|`low`) | `"low"` | Sensitivity tier of the source chunk: a security boundary (gates what may be surfaced) **and** a Qdrant payload-filter input (ADR-017). The Quarkus corpus is uniformly `low`. |

The `Document.id` field is always equal to `chunk_id`. The Qdrant point ID is set to this value
by Spring AI's `QdrantVectorStore`, making re-runs idempotent (ADR-008).

#### Drama corpus metadata (Folger Shakespeare, ADR-017 D12.6)

The drama corpus shares the common keys above (`chunk_id`, `source`, `title`, `sensitivity`,
`chunk_index`) and adds the keys below. `file_path` is the play file plus a per-speech suffix
(`Ham.xml#sp-0042`) so the deterministic point ID (ADR-008) stays unique per `<sp>`. These are the
typed `FilterSpec` axes (`character`/`act`/`scene`/`play`) plus the citation anchor (`ftln_start`).

| Key | Type | Example | Description |
|---|---|---|---|
| `character` | `String` (upper) | `"HAMLET"` | Speaker, uppercased — the `FilterSpec.character` axis (Qdrant `matchKeyword`) |
| `act` | `String` | `"3"` | Act number — `FilterSpec.act` axis |
| `scene` | `String` | `"1"` | Scene number — `FilterSpec.scene` axis |
| `play` | `String` | `"Hamlet"` | Play title (TEI `<title>`, title-case) — the `FilterSpec.play` axis; inferred from the query to narrow speaker-less drama questions to one play (~7× fewer chunks) |
| `line_type` | `String` (`dialogue`\|`stage_direction`) | `"dialogue"` | One `<sp>` speech, or a standalone `<stage>` direction |
| `ftln_start` | `Integer` | `1762` | Speech-head Folger Through Line Number — the citation anchor, surfaced via `Citation.ftln` (server-hydrated, invariant #14). FTLNs restart at 1 in every play, so an FTLN is unique only **within** a play. |

### Pipeline flow

```
CorpusSource.load()              — pluggable head (ADR-017; impl #1 = QuarkusAsciiDocCorpusSource)
  └ QuarkusDocsCloner.fetch()    — impl #1: sparse git clone at quarkus_ref tag
    → CorpusFilter.findFiles()   — impl #1: walks docs dir, excludes _* fragments
    → AsciiDocLoader.load()      — impl #1: asciidoctorj UNSAFE mode, resolves include::, walks the
                                   AST into per-section text + GitHub anchor slugs (flat-text fallback)
                                   ⇒ RawCorpusDocument (text + source metadata + sections, sensitivity=low)
  → Chunker.chunk()              — RawCorpusDocument → Document; TokenTextSplitter(800t / 100c),
                                   propagates source metadata + stamps chunk_id / chunk_index;
                                   section-aware when sections present (file-global index, source#anchor)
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
| #2 Folger TEI loader (`FolgerXmlCorpusSource`) | Folger Shakespeare (7 plays) | `produce`/`consume` | local Ollama bge-m3 (1024d) | namespace-aware StAX, one doc per `<sp>`; committed under `data/folger/` (CC BY-NC 3.0); citation/cost eval corpus (ADR-017 D12.6) |

The active impl is selected by `ingest.corpus` (default `quarkus`); each `CorpusSource.corpusId()`
is the selector. Drama is ingested into its own collection via the produce-run collection-name
override (`devrag_drama_1024`) — `ingestion` cannot reach `retrieval`'s registry, so it writes
through the single auto-configured store with the name overridden (no Modulith crossing).

### Collection namespacing (per corpus + dim)

Qdrant collections are namespaced by **corpus AND embedding dim** — dims are collection-locked
(ADR-003), and corpus identity is part of the collection key so the two corpora never bleed
across the store (a hard isolation boundary, not a soft payload tag).

| Corpus | Embedding | Collection |
|---|---|---|
| Quarkus | OpenAI 1536d | `devrag_oai_1536` |
| Quarkus | all-minilm 384d | `devrag_bge_384` (name kept for stability, ADR-003) |
| Quarkus | local Ollama bge-m3, 1024d | `devrag_bge_m3_1024` |
| drama (Folger) | local Ollama bge-m3, 1024d | `devrag_drama_1024` (ADR-017 D12.6) |

`CollectionNaming.of(corpusId, dim)` → `"devrag_" + corpusId + "_" + dim` produces the per-corpus
names. The Quarkus collections keep their legacy **provider-token** names (`oai`/`bge`, not the
corpus id), so the default corpus is special-cased to the auto-configured `VectorStore`;
`CollectionNaming` is only invoked for non-default corpora. `retrieval.internal.CorpusVectorStores`
is the registry that resolves a `corpusId` → `VectorStore` (default → the injected auto store; else
build-and-cache a `QdrantVectorStore`, calling `afterPropertiesSet()` to create the collection) —
keeping `retrieval` the sole `VectorStore` owner (invariant #15).

### Query-time corpus selection + filter (ADR-017 D12.6)

The corpus id (`CorpusKeys.CTX_CORPUS`) and a typed `FilterSpec(character, act, scene, sensitivity, play)`
(`CorpusKeys.CTX_FILTER`) ride the same `Query.context()` channel as `routing.*` (§2) — written by
`RagPromptBuilder` from `QueryRequest.corpus`/`filter`, copied onto the `Query` by the advisor, and
read at retrieve-time by `VectorStoreRetrieverAdapter`, which calls the 5-arg
`RetrievalService.retrieve(query, topK, minScore, corpusId, filter)`. Multi-hop (§3) inherits both
because each sub-query copies the parent context. When the corpus is unpinned (`"auto"` / null), the
`CorpusRouter` — a Haiku classifier mirroring the broad-vs-specific `QueryClassifier` (§2) — picks
one of the routable corpora; this is the kernel of federated retrieval. `FilterSpec → Filter.Expression`
is built inside `retrieval` (`FilterExpressionBuilder`, String EQ → `matchKeyword`); a future
date-range axis must use `GTE`/`LTE` range, since numeric EQ is rejected for non-integral values.

## 5b. RAG patterns considered

### HyDE (Hypothetical Document Embeddings)
Embed a generated hypothetical answer instead of the raw query — helps when query and corpus vocabularies diverge. **Deferred:** a full LLM round-trip before retrieval doubles latency, and the gain shows only under terminology mismatch, which can't be measured without the eval harness.

### CRAG (Corrective RAG)
Score retrieved docs and, if all fall below a threshold, fall back to web search or declare the query unanswerable. **Deferred:** needs a relevance classifier (second LLM / cross-encoder) and a conditional branch; the baseline similarity threshold already filters low-confidence chunks at lower cost.

### GraphRAG
Build an entity–relationship graph over the corpus and retrieve by traversal. **Deferred:** the NER + co-reference pre-processing is disproportionate for a single-user tool, and the well-structured Quarkus docs are dense enough that vector retrieval alone suffices.

### Self-RAG
A fine-tuned model decides whether to retrieve and critiques its own output to trigger another pass. **Deferred:** no off-the-shelf Anthropic endpoint for the fine-tune; the broad-vs-specific query router (§2) gets the skip-retrieval effect without one.

### Long-context "no-RAG"
Stuff the whole corpus into one 200 k-token request and drop retrieval. **Deferred:** the corpus is ~50 MB — far past the window for quality reasoning — per-request cost is prohibitive, and chunked retrieval is what enables the precise citation links ADR-009 requires.

The query router (§2) and multi-hop (§3) are the incremental agentic upgrades on this baseline.

## 6. Streaming architecture (ADR-015)

Token-by-token streaming, opt-in REST conversation memory, and the React chat UI ride on top of the
sync path — without disturbing it (MCP depends on the sync path).

### `Flux` on the Servlet stack — not WebFlux

`QueryController` (`POST /api/query/stream`) returns `Flux<ServerSentEvent<String>>`. Spring MVC
carries reactive return types via `ReactiveTypeHandler`, which adapts the `Flux` to an `SseEmitter`
internally and streams over Tomcat's async servlet support — **invariant #6 holds**. The
`spring-webflux` jar is on the classpath transitively (Spring AI's OpenAI client uses `WebClient`),
but the running server is embedded Tomcat: *returning a reactive type from an MVC controller does not
make the app reactive.* `WebMvcAsyncConfig` overrides the MVC async executor to a virtual-thread
`SimpleAsyncTaskExecutor` — the default warns it is unfit for production under load, and Boot's
`applicationTaskExecutor` backs off here because the multi-hop `Executor` bean (ADR-014 D6.5) trips
its `@ConditionalOnMissingBean(Executor.class)`.

### Delimited format, not streamed JSON

Streaming the sync path's `BeanOutputConverter` envelope would emit JSON fragments (`{"answer":"…`)
as "tokens." The stream instead uses a delimited format (prompt `rag-system-streaming.md`): the model
writes prose, then exactly one trailing line `CITED: [n, n]` of the 1-based indices it used.
`RagService.streamAnswer` calls `.stream().chatClientResponse()` (RAA attaches the retrieved documents
needed for hydration only on the finish-reason response) and:

- emits `token` SSE events until the running buffer first contains `\nCITED:`, then collects-but-
  suppresses the remainder so the citation line never reaches the UI;
- on completion parses `\nCITED:\s*\[(.*?)\]`, hydrates via `CitationHydrator`, emits one `citations`
  event;
- degrades a missing/malformed line to empty citations + a `warning` event (`citation-line-missing`);
  `CITED: []` is valid (no sources used); an LLM failure emits an `error` event, then the Flux
  completes.

The sync `POST /api/query` is untouched — still `BeanOutputConverter<LlmRagAnswer>` + the original
prompt, preserving the ADR-009/ADR-011 contract for MCP and other sync consumers.

### Transport + client

`POST` + JSON body + `X-Session-Id` header, parsed in the browser via `fetch().body.getReader()`.
Native `EventSource` is rejected: GET-only, cannot send a body or custom headers, and strips one
leading space after `data:` — which would corrupt whitespace-significant prose deltas (Spring writes
`data:` with no padding). Frontend: Vite + React + TS + Tailwind v4; the session id is
`crypto.randomUUID()` per tab in `sessionStorage` ("tab = conversation").

### Opt-in REST memory

`RagService.answer(QueryRequest, ChatClient)` — the **caller** selects the client: REST passes the
`@Primary` default, MCP tools pass `@Qualifier("mcpStateless")` (invariant #16, guarded by
`McpToolArchitectureTest`). `MessageChatMemoryAdvisor` is applied **per call, only when a non-blank
`X-Session-Id` is present** — never a default advisor on either client (the advisor asserts a
non-null conversation id, so baking it in would fail every session-less request). Order `-50`: after
the classifier (`-100`), before RAA (`0`) — history expands the query before retrieval. Store is
`InMemoryChatMemoryRepository` + `MessageWindowChatMemory(maxMessages = app.chat.memory.window)`
(default 20); **no persistence** — Cloud Run scale-to-zero clears it by design (durable Redis is the
`cloud` drop-in, ADR-016). MCP never supplies a session id, so it is always stateless (ADR-004). CORS
(`CorsConfig`) is scoped to `/api/**` (env origin `CORS_ALLOWED_ORIGIN`); `session.id` + `streaming`
MDC keys ride the same `ContextRegistry` seam onto the SSE Flux threads.

## 7. Deployment topology

Two scale-to-zero **Cloud Run** services in `europe-west1` on an all-free-tier managed stack, with
**keyless CI/CD** via GitHub Actions + Workload Identity Federation (no service-account-key JSON in
the repo). `git push origin main` builds the bootJar (cached Gradle, *outside* Docker → a
runtime-only `COPY`-the-jar image) and deploys; the image carries an AppCDS archive for cold-start.

| Service | Image | Serves | Scaling |
|---|---|---|---|
| `devrag-api` | Spring Boot bootJar (runtime-only Dockerfile) | REST `/api/**` + MCP Streamable HTTP `/mcp` | scale-to-zero, `--max-instances` capped |
| `devrag-ui` | nginx + built Vite SPA (`deploy/cloudbuild-ui.yaml`) | static React app, SPA fallback to `/index.html` | scale-to-zero |

**Managed services (free tier):** Qdrant Cloud (gRPC `6334`, `use-tls`, `initialize-schema`), Redis
Cloud (RedisJSON + RediSearch — required by `RedisChatMemoryRepository`; Memorystore is incompatible),
OpenAI embeddings, Anthropic Claude. **No VPC connector** — every dependency is reached over public
TLS, so the only unproven path is the TLS/auth handshake: smoke-boot the `cloud` profile locally
first (a `200` from `/actuator/health` ANDs the Qdrant + Redis indicators up).

**Secrets** live in Secret Manager and mount as env vars under a dedicated least-privilege runtime SA
(`devrag-run`, may read only its own secrets). **CORS is the deploy-time coupling:** the UI origin
isn't known until the UI deploys, so `CORS_ALLOWED_ORIGIN` is computed post-deploy and patched onto
the API as a comma-separated list covering both Cloud Run URL formats (`CorsConfig` splits it).
**Cost guardrails** on the public unauthenticated API: a per-IP Resilience4j rate limit plus a
Redis-backed global daily quota → HTTP 429 (fail-open), paired with provider spend caps and
`--max-instances`.

Ingestion is a separate one-off (`produce`/`consume` profiles from the bootJar, keepalive-hardened
Qdrant client), never the serving container. Operational how-to (reset · ingest · hybrid blue-green ·
CI/CD bootstrap · deploy · CORS · MCP verify) lives in the runbook — **`docs/RUNBOOK.md`**; the
request/architecture diagram is in **README → Architecture**.

## 8. Evaluation harness (ADR-018)

Quarkus AsciiDoc is the **measurement corpus**: the eval lab quantifies retrieval and answer
quality across the router / multi-hop / topK toggles rather than asserting they help. The harness drives the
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

## 9. Corpus pluggability (ADR-017)

The `CorpusSource` seam (§5) lets **one codebase** serve multiple public corpora — Quarkus AsciiDoc
(the measurement corpus) and Folger Shakespeare — from different profiles, not a fork. Adding a
corpus is a new `CorpusSource` impl + its own namespaced collection (§5); everything downstream
(chunk → embed → `VectorStore.add()`) is corpus-agnostic and shared.

**Metadata-filtered retrieval.** The retriever exposes Qdrant **native payload filtering** through
the `DocumentRetriever`: the typed `FilterSpec` (`character`/`act`/`scene`/`sensitivity`/`play`) rides the
routing seam as a retrieve-time parameter on `Query.context()` (ADR-013), read by the inner retriever
and applied as a Qdrant `Filter.Expression`; multi-hop sub-queries inherit it unchanged (§3). The
`retrieval` module owns the filter (invariant #15). `sensitivity: high|low` is a general primitive —
a security boundary (gates surfacing) and a filter input; all current corpora are `low`.

## 10. References

External docs and specs leaned on while building DevRAG (migrated from CLAUDE.md §9).

- **MCP cheat sheet** — https://www.webfuse.com/mcp-cheat-sheet
- **MCP spec (2025-11-25) overview** — https://modelcontextprotocol.io/
- **Spring AI — ChatClient + Advisors** — https://docs.spring.io/spring-ai/reference/api/chatclient.html
- **Spring AI — MCP server** — https://docs.spring.io/spring-ai/reference/api/mcp/mcp-server.html
- **Spring Modulith reference** — https://docs.spring.io/spring-modulith/reference/
- **Anthropic — "Building effective agents"** — https://www.anthropic.com/research/building-effective-agents
- **Quarkus docs source (corpus)** — https://github.com/quarkusio/quarkus/tree/main/docs/src/main/asciidoc
- **asciidoctorj** — https://github.com/asciidoctor/asciidoctorj
