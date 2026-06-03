# ADR-014 — Multi-hop retrieval via wrapper `DocumentRetriever` (Day 6)

**Status:** Accepted
**Date:** Day 6

## Context
Day 5 (ADR-013) made retrieval query-class-aware: a classifier labels a query broad vs
specific and the resolved `topK` flows to the retriever through the advisor-context seam.
But a single vector lookup still serves the whole query. Compositional questions ("how do
I configure a datasource *and* use it with Hibernate Panache?") retrieve against one
embedding that blends both concepts, so neither is covered well — the chunks that would
answer each half live in different parts of the corpus.

Day 6 adds **multi-hop retrieval**: decompose the query into sub-queries, retrieve each
independently, and fuse the ranked lists. The open questions Day 5 left were *where* the
fan-out lives (advisor vs retriever), *whether* decomposition couples to the router, *how*
sub-results merge, and *how* per-sub `topK` is chosen. This ADR locks those.

ADR-011 locks the RAG pipeline; ADR-013 locks the router seam. This ADR composes on both
without changing them: the Day-5 retriever is untouched, RAA still sees one retriever bean.

## Decision

### D6.1 — Multi-hop lives in a wrapper `DocumentRetriever`, not an advisor
`MultiQueryDocumentRetriever` wraps the Day-5 retriever. RAA sees a single `DocumentRetriever`
(the wrapper, `@Primary`); fan-out + fusion are internal to it. Rejected (a): an advisor
that fuses — RAA owns the single retrieve→augment step and re-entering the advisor chain to
fan out fights the framework. The wrapper is the natural seam: it receives a `Query`, and a
`Query` is exactly what each sub-retrieval needs.

### D6.2 — Decomposer always runs (when enabled), parallel with the router
The decomposer is **not** coupled to the router's broad/specific verdict (rejected option b).
A specific query can still be compositional. `PreRetrievalClassificationAdvisor` (renamed
from Day-5's `QueryRouterAdvisor`) now fires `QueryClassifier.classify` **and**
`QueryDecomposer.decompose` in parallel via `CompletableFuture.supplyAsync(..., multihopExecutor)`
and joins both — the decomposition is a second pre-retrieval classification on the same
request thread, so it shares the advisor.

### D6.3 — Reuse the `@Qualifier("classifier")` Haiku bean for the decomposer
The decomposer is the same class of cheap, fast, structured pre-retrieval call as the
router. It reuses the Day-5 Haiku `ChatClient` rather than declaring a new bean.

### D6.4 — Per-sub `topK` is configured, not inherited
Each sub-query retrieves with `app.rag.multihop.per-sub-top-k` (default 5), **not** the
router's broad/specific `topK`. Rationale: the router's `topK` is sized for a single
whole-query lookup; a sub-query is narrower and N of them run, so a fixed modest per-sub
`topK` with a post-fusion cap controls the total better than N × broad-`topK`.

**Per-sub `topK` channel.** Rather than introduce a new context key, the wrapper writes
`routing.topK = perSubTopK` (ADR-013 `RoutingKeys.CTX_TOP_K`) into each sub-query's context.
The Day-5 inner retriever's read-time precedence then applies **unchanged** — zero change to
that class. It also stamps `routing.source = multihop-sub` (new `RoutingKeys.SRC_MULTIHOP_SUB`)
so the inner-retriever log line is honest: without it the line would read `src=router topK=5`
when the `topK` actually came from multi-hop config, not the classifier's verdict.

### D6.5 — Parallelism via a shared virtual-thread executor
A single `@Bean(destroyMethod = "shutdown") ExecutorService multihopExecutor =
Executors.newVirtualThreadPerTaskExecutor()` serves both fan-out sites (the advisor's
router+decomposer pair and the retriever's sub-query lookups). Virtual threads fit:
every task is an I/O-bound LLM or vector call. `destroyMethod = "shutdown"` is the
**graceful** drain — verified against the JDK that it calls `shutdown()` (lets in-flight
retrievals finish), not `shutdownNow()` (which would interrupt them).

### D6.6 — RRF fusion (Reciprocal Rank Fusion)
`RrfFuser.fuse(rankedLists, k, cap)` computes `rrfScore = Σ 1/(k + rank_i)` per document
across the lists it appears in (1-based rank), dedupes by `Document.id` (= `chunk_id`,
ADR-008), sorts descending, takes top `cap`. `k` default 60. Rejected: dedupe-only fusion
(loses the cross-list agreement signal — a chunk surfaced by multiple sub-queries is
more relevant, and RRF rewards exactly that). RRF is rank-based not score-based, so it
fuses lists whose similarity scores aren't comparable across sub-queries.

### D6.7 — Citation hydration unchanged
The fused list is what the LLM sees; RAA formats it with 1-based `[n]` markers exactly as
Day 3. `CitationHydrator` maps index → `fusedDocs.get(n-1)`. ADR-009's contract (LLM never
emits URLs/sections, server hydrates) holds verbatim. Multi-hop is invisible to citation.

### D6.8 — Score policy: never overwrite `Document.score`
`Document.score` stays the original similarity score from the inner retriever (Day-5
logging semantics depend on it). The fused score goes into `metadata.rrf_score` (Double) on
a **fresh** `Document`. Rejected: overwriting `Document.score` with the fused score — it
would silently change what every downstream `score` reader means. Note: `Document.mutate()`
shares the original metadata map reference, so `RrfFuser` copies the metadata into a new map
before adding `rrf_score`, otherwise the write leaks back into the input document.

### D6.9 — `app.rag.multihop.enabled` bypass switch
Master switch (mirrors Day-5 D5.6 `router.enabled`). `false` → the decomposer never runs and
the wrapper always delegates straight to the inner retriever = **exact Day-5 behavior**. The
wrapper also bypasses per-request whenever the decomposition yields ≤1 sub-query (atomic
query, or decomposer fail-safe), so the single-query path is always the unchanged Day-5 path.

### Observability (mirrors Day-5 D13.4/D13.5)
New `multihop.*` keys in a public `com.devrag.agent.MultihopKeys` named-interface (same
Modulith reasoning as `RoutingKeys`, D13.3): `enabled`, `subQueries`, `subQueryCount`,
`preFusionCount`, `postFusionCount`. The advisor writes `enabled`/`subQueries`/`subQueryCount`;
the retriever writes the two fusion counts. `DevRagApplication.main()` registers the scalar
keys with `ContextRegistry` so they ride the Reactor seam onto `ai-advisor-N`; the advisor's
`after()` clears the `multihop.*` MDC entries (per-request cleanup, pooled threads). The dev
logback pattern gains `mh=%X{multihop.subQueryCount:-0}`. Response payload gains a
`metadata.multihop` block (`subQueries`, `preFusionCount`, `postFusionCount`), present only
when multi-hop ran (`@JsonInclude(NON_NULL)`).

### Plumbing note: `ChatClientResponse` over `ChatResponse`
RagService calls `.chatClientResponse()` rather than `.chatResponse()` because the multi-hop
fusion counts (`multihop.preFusionCount`, `multihop.postFusionCount`) are written into the
retriever's `query.context()` and only the `ChatClientResponse` wrapper exposes that
post-chain context map. `ChatResponse` carries only the model output; the advisor context is
lost at that boundary. Verified against Spring AI M8 source:
`RetrievalAugmentationAdvisor.after()` preserves the context map onto
`ChatClientResponse.context()`.

## Alternatives considered
- **(b) Router-coupling the decomposer** — reject. Specific queries can be compositional;
  coupling would skip decomposition exactly when a precise multi-part question needs it.
- **(a) Advisor-based fusion** — reject. Re-entering the advisor chain to fan out fights
  RAA's single retrieve→augment contract; the retriever is the natural fan-out seam (D6.1).
- **Score-overwrite in `Document.score`** — reject. Breaks Day-5 logging semantics and every
  downstream `score` reader; `metadata.rrf_score` is additive and non-destructive (D6.8).
- **Sequential fan-out** — reject. N blocking I/O calls in series; virtual-thread fan-out is
  ~1 sub-query of latency instead of N (D6.5).
- **Dedupe-only fusion** — reject. Discards the multi-list agreement signal RRF captures
  (D6.6).
- **New `multihop.perSubTopK` context key** — reject. Reusing `routing.topK` means the Day-5
  retriever needs zero change; a second key would split the same job across two channels (D6.4).

## Cross-references
- **ADR-008** — deterministic `chunk_id`; RRF dedupes by `Document.id` = that id.
- **ADR-009** — citation hydration contract; unaffected (D6.7).
- **ADR-010** — retrieval module boundary; the wrapper stays in `agent.internal`, the inner
  retriever still owns the only `VectorStore` reference.
- **ADR-013** — Day-5 advisor seam, `RoutingKeys`, `ContextRegistry` propagation; this ADR
  renames the advisor (`QueryRouterAdvisor` → `PreRetrievalClassificationAdvisor`) and
  composes on the same seam.

## Consequences
- **Day-5 closure is regression-guarded.** `multihop.enabled=false` reproduces exact Day-5
  retrieval; the runbook smoke #1 asserts it (no `multihop` block, `mh=0`, same chunk count).
- **Latency.** A compositional query now costs: 1 decomposer Haiku call (parallel with the
  router, so ~free on the wall clock) + N parallel sub-retrievals (~1 retrieval of latency) +
  fusion (in-memory, negligible). Versus Day-5's single retrieval, the marginal cost is the
  decomposer round-trip, hidden under the router call.
- **Fan-out is bounded.** `max-sub-queries` (4) caps decomposer output; `post-fusion-cap` (10)
  caps what reaches the LLM. No unbounded growth.
- **Deferred:** MMR / cross-encoder rerank on the fused pool (the fused list is a natural
  rerank input); per-sub-query latency metrics (Day 8). Tracked in CLAUDE.md §12.
