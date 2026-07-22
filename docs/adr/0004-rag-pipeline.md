# RAG Pipeline

_Consolidates ADR-011 (rag-pipeline) + ADR-013 (query-router) + ADR-014 (multi-hop-retrieval)._

## ADR-011 — RAG Pipeline Implementation

**Status:** Accepted (Day 3)

**Context.** Day 3 wires the baseline RAG flow: retrieval → context-augmented LLM call → server-hydrated citations. Spring AI 2.0.0-M7 ships `spring-ai-rag` (separate artifact from the model starters) with `RetrievalAugmentationAdvisor` (RAA) — the canonical advisor-based RAG pattern — plus `DocumentRetriever`, `QueryAugmenter`, and `Query`.

**Decision.**

### a) Advisor over imperative
RAG is wired via `RetrievalAugmentationAdvisor` applied as `.advisors(ragAdvisor)` on the `ChatClient`, not by calling `retrievalService.retrieve(...)` directly in `RagService`. This is the canonical Spring AI 2.0 pattern and produces a uniform substrate for Days 4–6 (MCP tools, query routing, multi-hop) as advisor compositions on the same `ChatClient`.

### b) Structured output with index-only citations
`BeanOutputConverter<LlmRagAnswer>` parses the LLM's JSON. `LlmRagAnswer` carries only `answer: String` and `citedSourceIndices: List<Integer>` — never URLs, titles, or metadata. `Citation` records are hydrated server-side from the retrieved `Document` list by `CitationHydrator`, mapping integer indices to each doc's metadata. **Consequence:** the LLM cannot invent or paraphrase URLs, file paths, or `quarkus_ref` values. Out-of-range or duplicate indices are dropped with a WARN.

### c) ContextualQueryAugmenter with allowEmptyContext + indexed documentFormatter
- `allowEmptyContext(true)` — when retrieval returns zero chunks, RAA forwards the empty result to the LLM rather than short-circuiting. The system prompt instructs the canonical "The provided Quarkus documentation does not cover this topic.", giving a deterministic out-of-scope answer instead of an exception.
- Custom `documentFormatter` prefixes each doc with its 1-based index `[1]`, `[2]`, … — without these the LLM cannot reliably populate `citedSourceIndices` or place inline `[n]` markers (see ADR-009 D9.3). The default formatter omits index markers.

### d) System prompt via String.replace, not PromptTemplate
`RagService.renderSystemPrompt(formatInstructions)` uses `String.replace("{format}", formatInstructions)` instead of `PromptTemplate`. `PromptTemplate`'s `{var}` syntax collides with `BeanOutputConverter.getFormat()`, which emits a JSON schema string containing literal `{`/`}` the template engine would parse as variables. `String.replace` avoids the escape-quoting tax for a single substitution.

### e) CitationHydrator over Document, not RetrievedChunk
`CitationHydrator.hydrate(indices, documents)` accepts `List<org.springframework.ai.document.Document>` directly. Documents flow back via `ChatResponse.getMetadata().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT)` (key `"rag_document_context"`). Aligns with invariant 8 ("Chunks are `Document`. No custom Chunk type.") and removes a pointless Document → RetrievedChunk → Document conversion.

**Consequences.**
- Day 4 MCP tools, Day 5 query router, and Day 6 multi-hop fusion layer additional advisors on the same `ChatClient` without re-implementing retrieval orchestration.
- `RagService` becomes ~120 lines: configure prompt, call advised `ChatClient`, parse, hydrate.
- Splitting retrieval-time vs LLM-time stopwatch metrics is no longer possible without instrumenting advisor internals; `retrievalMs` records the full advised call, `llmMs` records post-processing (parse + hydration). Field names preserved for API stability.
- The structured-output contract (`LlmRagAnswer`) is the public LLM I/O schema; future agent additions must keep `citedSourceIndices` semantics intact.
- Graceful degradation: malformed JSON → `answer = rawResponse, citations = []` and `"structured-output-parse-failed"` appended to `metadata.warnings`. The API stays 200.

## ADR-013 — Query router via advisor-context (Day 5)

**Status:** Accepted (Day 5)

**Context.** Day 5 adds query-class-aware retrieval: broad queries get more chunks, specific ones fewer. The routing decision, made on the request thread, must reach the document retriever — which runs on RAA's own `ai-advisor-N` executor — without per-request advisor reconstruction, request-scoped beans, or thread-locals. ADR-011 locks the broader pipeline; this ADR locks the *router*.

**Decision.**

### D13.1 — Write-time precedence resolution via advisor context
`PreRetrievalClassificationAdvisor implements BaseAdvisor` runs *before* RAA (`order = -100`, RAA's is `0`). In `before()` it writes resolved `topK` into `ChatClientRequest.context()`; RAA propagates that map onto `Query.context()` (verified in M8 source: `RetrievalAugmentationAdvisor.before` line 108 → 115). The retriever reads from `query.context()` at retrieve-time. Single seam, no auxiliary state.

Three-branch precedence at write-time:
1. `app.rag.router.enabled=false` → stamp `routing.source=default`; no classification.
2. Caller already wrote `routing.topK` (REST/MCP pre-population for explicit `topK`) → stamp `routing.source=explicit`; skip the classifier.
3. Otherwise → call `QueryClassifier` (Haiku 4.5 via `@Qualifier("classifier")`), resolve `topK` from the label, write `routing.topK` / `routing.label` / `routing.source=router`.

Defaults: `app.rag.router.top-k.broad=10`, `.specific=3`, `enabled=true`.

### D13.2 — Single `DocumentRetriever` bean, read-time topK
`RetrievalServiceDocumentRetriever` stays a singleton with constructor `defaultTopK` (`app.rag.top-k`, default `5`). `retrieve(Query)` reads `routing.topK` from `query.context()`; missing key OR non-`Integer` falls back to `defaultTopK` — defensive, never throws. This is the **only** place `topK` is consulted at read-time. Per-request advisor reconstruction, request-scoped beans, and thread-locals were all rejected; the advisor-context seam is Spring AI's native inter-advisor coordination mechanism.

### D13.3 — `RoutingKeys` named-interface
The six string keys (`routing.topK` / `.label` / `.source` plus `explicit`/`router`/`default` values) live in a public `com.devrag.agent.RoutingKeys` final class. Boundary: `PreRetrievalClassificationAdvisor` is in `com.devrag.agent.internal` and Modulith blocks cross-module references to `internal` types; `DevRagApplication` (root package) needs the keys for `ContextRegistry` registration, so extracting them to the named-interface package makes them accessible without piercing the boundary. The `routing.*` namespace is public contract.

### D13.4 — `ContextRegistry` registration of `routing.*` keys
`Hooks.enableAutomaticContextPropagation()` (Day 3) does **not** propagate arbitrary MDC keys — only those registered via `ContextRegistry.registerThreadLocalAccessor`. Day 3 registered `correlationId` only; Day 5 extends `DevRagApplication.main()` to register `routing.topK`, `routing.label`, `routing.source`. Without this, the values stay on the request thread and the `ai-advisor-N` retrieval log line lacks the routing decision.

### D13.5 — MDC enrichment + per-request cleanup in `after()`
The advisor mirrors its context writes to MDC in `before()`. Tomcat threads are pooled and `CorrelationIdFilter` only clears `correlationId`, so `after()` does `MDC.remove(...)` for the three `routing.*` keys to prevent leakage into the next request. Logback pattern (`!cloud & !mcp-stdio` and `mcp-stdio` blocks) renders `[corr=%X{correlationId:-} src=%X{routing.source:-} label=%X{routing.label:-} topK=%X{routing.topK:-}]`. Cloud profile uses `LogstashEncoder` (auto-includes all MDC).

### D13.6 — Classifier smoke gated by profile *(runner since removed)*
`ClassifierSmokeRunner` in `com.devrag.agent.internal`, gated by `@Profile("classifier-smoke")` (was originally a `CommandLineRunner` on `DevRagApplication` hitting Anthropic on every startup, including tests). Opt in with `--spring.profiles.active=...,classifier-smoke` to validate the `@Qualifier("classifier")` ChatClient against a real key. **The decision that mattered — never hit a paid API on startup — stands; the throwaway runner itself was deleted in the 2026-07 cleanup once the classifier wiring was covered by tests.**

**Consequences.**
- **MCP `answer_question` no longer "lies" about `topK`** — the parameter (1-50) is honored end-to-end via the explicit branch. Day-4 deferral closed.
- **REST `/api/query` `topK`** (`@Max(50)`) honored the same way.
- **The router is a building block, not a feature gate.** Day-6 multi-hop composes further advisors on the same chain.
- The classifier is a fast Haiku call but still a network round-trip per uncached request; if latency becomes load-bearing: cache by normalized query, batch with the main call, or gate behind a length heuristic (deferred until measured).

## ADR-014 — Multi-hop retrieval via wrapper `DocumentRetriever` (Day 6)

**Status:** Accepted (Day 6)

**Context.** Day 5 made retrieval query-class-aware, but a single vector lookup still serves the whole query. Compositional questions ("configure a datasource *and* use it with Hibernate Panache?") retrieve against one embedding that blends both concepts, so neither is covered well. Day 6 adds **multi-hop retrieval**: decompose the query into sub-queries, retrieve each independently, and fuse the ranked lists. This ADR composes on ADR-011 and ADR-013 without changing them — the Day-5 retriever is untouched, RAA still sees one retriever bean.

**Decision.**

### D6.1 — Multi-hop lives in a wrapper `DocumentRetriever`, not an advisor
`MultiQueryDocumentRetriever` wraps the Day-5 retriever. RAA sees a single `DocumentRetriever` (the wrapper, `@Primary`); fan-out + fusion are internal. Rejected (a): an advisor that fuses — RAA owns the single retrieve→augment step and re-entering the advisor chain to fan out fights the framework. The wrapper is the natural seam: it receives a `Query`, exactly what each sub-retrieval needs.

### D6.2 — Decomposer always runs (when enabled), parallel with the router
The decomposer is **not** coupled to the router's broad/specific verdict (rejected option b) — a specific query can still be compositional. `PreRetrievalClassificationAdvisor` (renamed from Day-5's `QueryRouterAdvisor`) fires `QueryClassifier.classify` **and** `QueryDecomposer.decompose` in parallel via `CompletableFuture.supplyAsync(..., multihopExecutor)` and joins both.

### D6.3 — Reuse the `@Qualifier("classifier")` Haiku bean for the decomposer
Same class of cheap, fast, structured pre-retrieval call as the router; reuses the Day-5 Haiku `ChatClient` rather than declaring a new bean.

### D6.4 — Per-sub `topK` is configured, not inherited
Each sub-query retrieves with `app.rag.multihop.per-sub-top-k` (default 5), **not** the router's broad/specific `topK` (which is sized for a single whole-query lookup). A fixed modest per-sub `topK` with a post-fusion cap controls the total better than N × broad-`topK`. **Channel:** rather than a new context key, the wrapper writes `routing.topK = perSubTopK` (`RoutingKeys.CTX_TOP_K`) into each sub-query's context, so the Day-5 read-time precedence applies unchanged. It also stamps `routing.source = multihop-sub` (`RoutingKeys.SRC_MULTIHOP_SUB`) so the inner-retriever log line is honest.

### D6.5 — Parallelism via a shared virtual-thread executor
`@Bean(destroyMethod = "shutdown") ExecutorService multihopExecutor = Executors.newVirtualThreadPerTaskExecutor()` serves both fan-out sites (advisor's router+decomposer pair, retriever's sub-query lookups). Every task is an I/O-bound LLM or vector call. `destroyMethod = "shutdown"` is the **graceful** drain (verified: calls `shutdown()`, lets in-flight retrievals finish; not `shutdownNow()`).

### D6.6 — RRF fusion (Reciprocal Rank Fusion)
`RrfFuser.fuse(rankedLists, k, cap)` computes `rrfScore = Σ 1/(k + rank_i)` per document across the lists it appears in (1-based rank), dedupes by `Document.id` (= `chunk_id`, ADR-008), sorts descending, takes top `cap`. `k` default 60. Rejected dedupe-only fusion (loses the cross-list agreement signal — a chunk surfaced by multiple sub-queries is more relevant, which RRF rewards). RRF is rank-based not score-based, so it fuses lists whose similarity scores aren't comparable across sub-queries.

### D6.7 — Citation hydration unchanged
The fused list is what the LLM sees; RAA formats it with 1-based `[n]` markers as in Day 3. `CitationHydrator` maps index → `fusedDocs.get(n-1)`. ADR-009's contract holds verbatim; multi-hop is invisible to citation.

### D6.8 — Score policy: never overwrite `Document.score`
`Document.score` stays the original similarity score from the inner retriever (Day-5 logging depends on it). The fused score goes into `metadata.rrf_score` (Double) on a **fresh** `Document`. Rejected overwriting `Document.score` (would silently change every downstream `score` reader). Note: `Document.mutate()` shares the original metadata map reference, so `RrfFuser` copies metadata into a new map before adding `rrf_score`, else the write leaks back into the input document.

### D6.9 — `app.rag.multihop.enabled` bypass switch
Master switch (mirrors D5.6 `router.enabled`). `false` → the decomposer never runs and the wrapper delegates straight to the inner retriever = **exact Day-5 behavior**. The wrapper also bypasses per-request whenever decomposition yields ≤1 sub-query (atomic query, or decomposer fail-safe).

### Observability (mirrors D13.4/D13.5)
New `multihop.*` keys in a public `com.devrag.agent.MultihopKeys` named-interface (same Modulith reasoning as `RoutingKeys`): `enabled`, `subQueries`, `subQueryCount`, `preFusionCount`, `postFusionCount`. The advisor writes `enabled`/`subQueries`/`subQueryCount`; the retriever writes the two fusion counts. `DevRagApplication.main()` registers the scalar keys with `ContextRegistry`; the advisor's `after()` clears the `multihop.*` MDC entries. Dev logback pattern gains `mh=%X{multihop.subQueryCount:-0}`. Response payload gains a `metadata.multihop` block (`subQueries`, `preFusionCount`, `postFusionCount`), present only when multi-hop ran (`@JsonInclude(NON_NULL)`).

### Plumbing note: `ChatClientResponse` over `ChatResponse`
`RagService` calls `.chatClientResponse()` rather than `.chatResponse()` because the fusion counts are written into the retriever's `query.context()` and only the `ChatClientResponse` wrapper exposes that post-chain context map. Verified against Spring AI M8: `RetrievalAugmentationAdvisor.after()` preserves the context map onto `ChatClientResponse.context()`.

**Cross-references.** ADR-008 (deterministic `chunk_id`; RRF dedupes by `Document.id` = that id); ADR-009 (citation hydration, unaffected — D6.7); ADR-010 (retrieval boundary; the wrapper stays in `agent.internal`, the inner retriever still owns the only `VectorStore` reference); ADR-013 (Day-5 advisor seam, `RoutingKeys`, `ContextRegistry`; this ADR renames `QueryRouterAdvisor` → `PreRetrievalClassificationAdvisor` and composes on the same seam).

**Consequences.**
- **Day-5 closure is regression-guarded.** `multihop.enabled=false` reproduces exact Day-5 retrieval; runbook smoke #1 asserts it.
- **Latency.** A compositional query costs: 1 decomposer Haiku call (parallel with the router, ~free on the wall clock) + N parallel sub-retrievals (~1 retrieval of latency) + fusion (negligible).
- **Fan-out is bounded.** `max-sub-queries` (4) caps decomposer output; `post-fusion-cap` (10) caps what reaches the LLM.
- **Deferred:** MMR / cross-encoder rerank on the fused pool; per-sub-query latency metrics (Day 8).
