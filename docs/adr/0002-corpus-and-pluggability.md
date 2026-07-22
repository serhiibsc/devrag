# Corpus and Pluggability

_Consolidates ADR-002 (corpus) + ADR-017 (pluggable-corpus)._

## ADR-002 — Corpus: Quarkus AsciiDoc from quarkusio/quarkus

**Status:** Accepted

**Context.** Need a non-trivial, publicly available documentation corpus that demonstrates real-world ingestion competency beyond the typical Markdown example.

**Decision.** Use the official Quarkus documentation in AsciiDoc, sourced via shallow git clone of `docs/src/main/asciidoc/` from `quarkusio/quarkus`, pinned to tag **`3.36.0`** (latest stable as of 2026-05-25; `io.quarkus:quarkus-bom:3.36.0`).

The ref is externalised as `quarkus.docs.ref` in `application.yml` so it can be overridden without code changes. Every ingested chunk carries the ref as metadata (`quarkus_version`), making citations version-aware. Parse with **asciidoctorj** (JVM port of Asciidoctor), traversing the AST rather than regex. Resolve `include::` directives during ingestion; skip unresolved includes gracefully.

**Consequences.**
- Pinned tag makes the demo reproducible; citations state "Quarkus 3.36.0" rather than "main".
- AsciiDoc macros (`include::`, `xref::`, `ifdef::`) require AST traversal — more complex than Markdown but correct.
- Shallow clone (`--depth 1 --branch 3.36.0`) keeps ingestion fast (~100 MB vs multiple GB for full history).
- Quarkus docs are comprehensive (~1,000+ pages) — a meaningful corpus for retrieval-quality evaluation.
- To re-ingest against a newer release: update `quarkus.docs.ref`, drop and recreate the Qdrant collection, re-run ingestion.

## ADR-017 — Pluggable corpus (`CorpusSource`), multi-corpus, sensitivity tags, filtered retrieval

**Status:** Accepted (Day 8: `CorpusSource` seam + sensitivity schema → Day 12: second public corpus, filtered retrieval)

**Context.** ADR-002 locked a single corpus: Quarkus AsciiDoc, parsed via asciidoctorj. The ingestion pipeline is corpus-specific only at its head (the AsciiDoc loader) and generic from chunking onward (`TokenTextSplitter` → deterministic chunk ids → embed → `VectorStore.add`). With eval / measurement now the spine (ADR-018), **Quarkus becomes the measurement corpus**; to prove the architecture generalizes, the loader head becomes pluggable. The project ships two **public** corpora (Quarkus + Folger Shakespeare) from one codebase.

**Decision.**

### D8.1 — `CorpusSource` loader abstraction (the seam)
A `CorpusSource` interface in the `ingestion` module is the pluggable head: it yields `RawCorpusDocument`s (source text + metadata — source id, url/section where applicable, `sensitivity`) for the rest of the pipeline to consume unchanged. The Quarkus AsciiDoc loader (asciidoctorj → Jsoup) is **impl #1**. Everything downstream of the loader — chunking, deterministic chunk ids (ADR-008), Resilience4j embedding, `VectorStore.add` (ADR-007) — is corpus-agnostic and shared. One pipeline, swappable head.

### D8.2 — Collections namespaced per corpus **and** per dim
ADR-003 namespaced Qdrant collections by embedding dim (`devrag_oai_1536`, `devrag_bge_384`) because vector dims are collection-locked. This ADR extends the namespace key to include the **corpus**, so corpus identity is part of the collection key: a query targets exactly one corpus and the two never bleed across the vector store — a hard isolation boundary, not a soft tag. Quarkus keeps its legacy provider-token collection name (`devrag_oai_1536`) for stability; `CollectionNaming` is only invoked for non-default corpora.

### D8.3 — `sensitivity` metadata key (general primitive)
A `Document.metadata` key `sensitivity: high | low` lands **Day 8** as part of the chunk schema (invariant 8: metadata schema lives in `Document.metadata`, documented in DESIGN.md). It is dual-purpose: (1) a value that can gate what is surfaced; (2) a **retrieval filter input** — Qdrant payload filtering (D12.3) can include/exclude by sensitivity. Landing the schema Day 8 while filter wiring lands Day 12 means the filter needs **no re-ingestion** later. All current corpora are `sensitivity="low"`.

### D12.3 — Metadata-filtered retrieval
The retriever gains Qdrant **native payload filtering** exposed through the `DocumentRetriever`: `sensitivity` (and, designed-in, a date-range/temporal axis). It composes on existing seams — the filter is a retrieve-time parameter carried on `Query.context()` (ADR-013's channel), read by the Day-5 inner retriever and applied as a Qdrant filter; the Day-6 multi-hop wrapper (ADR-014) is unaffected because each sub-query inherits the same context. The `retrieval` module (ADR-010) still owns the only `VectorStore` reference — the filter is built there, not in `agent`. Rejected: a post-retrieval Java predicate — native payload filtering pushes the predicate into the vector search (correct top-k *under* the filter); post-filtering discards candidates after top-k and silently under-retrieves.

**Update — filter UX direction (planned, tracked in ROADMAP).** The typed `FilterSpec` is the right retrieval *primitive* (recall ~13%→~79% for ambiguous single-speaker drama queries, D12.6), but a **manual, persistent UI control** is the wrong surface: it burdens the user, is redundant once semantic search isolates the speaker, and **persists across turns to silently starve follow-ups**. Verified: "Polonius's advice to Laertes" answers with *or* without the filter, but the follow-up "what was the result of their conversation" **REFUSES** with a stale POLONIUS filter and **ANSWERS** without it — the contextualizer resolved the anaphora; the stale filter, not memory, was the failure. Direction: **infer the `FilterSpec` per-turn from the NL query** (same LLM-classifier pattern as `CorpusRouter` / `QueryContextualizer`), show it in the "Interpreted as…" chip ("searching POLONIUS's speeches"), demote the dropdown to an optional override, and **auto-relax** (retry unfiltered) on empty filtered retrieval. Conversation / multi-person questions infer *no* filter → broad retrieval.

### D12.6 — Second **public** corpus (Folger Shakespeare) + query-time corpus selection
A second public corpus validates the D8.1 seam once more — a genuinely different source format (TEI XML) and a query-time **selector + filter**.

- **Commit-not-fetch.** The 7 Folger play files (Hamlet, Macbeth, Romeo & Juliet, A Midsummer Night's Dream, The Merchant of Venice, The Taming of the Shrew, Othello) are committed under `data/folger/` with CC BY-NC 3.0 attribution (`data/folger/ATTRIBUTION.md`). Small (7 files), the license permits redistribution, and committing makes the build reproducible and network-free at deploy.
- **Loader.** `FolgerXmlCorpusSource` (another `CorpusSource` impl, `@Profile({"produce","consume"})`) parses each `<sp>` speech with namespace-aware StAX (no regex; DTD/external entities disabled — XXE-hard). Metadata per doc: `character`, `act`, `scene`, `play`, `line_type`, `ftln_start`, `source` (Folger play URL), `sensitivity="low"`, `title`. **`ftln_start`** is the speech-head Folger Through Line Number — a stable, verifiable citation anchor surfaced through `Citation.ftln` (server-hydrated, invariant 14).
- **Collection-per-corpus.** `CollectionNaming.of("drama", 1024)` → `devrag_drama_1024` (D8.2 corpus+dim namespacing), indexed with the **same** local Ollama `bge-m3` (1024d) as the Quarkus public corpus. `retrieval.internal.CorpusVectorStores` is the per-corpus registry that builds + caches the manually-constructed `QdrantVectorStore` (and calls `afterPropertiesSet()` to create the collection) — still the only `VectorStore` owner (invariant 15).
- **Query-time selector + filter (realizes D2).** The corpus id rides `CorpusKeys.CTX_CORPUS` and the typed `FilterSpec(character, act, scene, sensitivity, play)` rides `CorpusKeys.CTX_FILTER` on the same `Query.context()` channel as `routing.*` (ADR-013) — so multi-hop (ADR-014) inherits both for free. `FilterSpec → Filter.Expression` is built inside `retrieval` via `FilterExpressionBuilder` (String EQ → `matchKeyword`). The `play` axis is inferred for speaker-less drama questions (narrows the 7-play corpus to one, ~7×) using the already-ingested `play` metadata — an index build over existing points, no re-ingest.
- **`CorpusRouter` ("auto").** When the corpus is unpinned, a Haiku classifier (mirroring the broad-vs-specific `QueryClassifier`) picks one of the routable corpora — the kernel of federated retrieval. Precedence mirrors topK: an explicit corpus skips the router; router-disabled → `CorpusIds.DEFAULT`; a parse failure fails safe to `DEFAULT`.
- **D2 numeric-EQ caveat.** `FilterExpressionBuilder` String EQ maps to `matchKeyword` (used for `character`/`act`/`scene`/`play`); **numeric EQ is rejected for non-integral values**, so a future date-range filter must use `GTE`/`LTE` range, never numeric EQ. `ftln_start` is stored numeric (range-capable) but is *not* an EQ filter axis today.
- **Eval.** A deterministic citation/cost eval (ADR-018-style harness, `docs/eval/shakespeare.yaml`, 38 question→`(play, FTLN)` pairs) scores each arm's cited line against the committed TEI ground truth (`FtlnIndex`) — no LLM judge. Result (`docs/experiments/shakespeare-2026-06-29.md`, 3 arms): a cheap model + RAG (Haiku) is **citation-accurate 82%** vs the frontier-alone baseline's (Sonnet) **3%** (Δ +79 pp), at comparable cost. Both models *know* the lines (**quote-real 82% / 87%**) — only RAG can *cite* them. Findings:
  - **Retrieval is the whole game.** Semantic-only recall@8 over Early-Modern verse is ~13%; the `character` metadata filter (the real UI workflow) lifts it to **~79%@8** (97%@40). That filter, not the answer model, is what makes drama RAG work — quantified by a free no-LLM recall probe.
  - **Grounding vs correctness are different axes.** *citation-acc* (cited a real speech containing its quote — anti-fabrication) can exceed golden-recall and is solved by RAG. *cited-golden* (the exact expected speech — correctness) is **retrieval-bound** (~76%, ceiling = recall 79%). The next lever for correctness is **hybrid BM25 + vector** (parked D3): a lexical match on rare tokens ("Frailty", "dagger") catches semantic misses. Prompt/topK tuning is exhausted; recall is the bound.
  - **The expensive model buys grounding, not correctness.** Opus + RAG hits **100% citation-acc / 100% quote-real** (never fabricates) but the **same 76% cited-golden** as Haiku — at **~6× the cost**. Correctness is recall-bound, and the cheap model already saturates it: you need *better retrieval*, not a bigger answer model.

### D3 — Hybrid retrieval: dense + BM25 sparse with Qdrant server-side RRF — **Accepted 2026-07-08** (was Parked)

**Problem (two symptoms, one root cause — dense-only under-retrieval).** (a) MCP `search_docs`
returned `[]` on exact-quote queries ("to thine own self be true"): the OpenAI-calibrated `0.5`
cosine floor filters out bge-m3 drama scores that legitimately sit below it. (b) Drama
*cited-golden* (~76%) is capped by the ~79%@8 retrieval-recall ceiling (D12.6 findings above) —
correctness is recall-bound, not model-bound. A per-corpus threshold knob would paper over (a) and
do nothing for (b); hybrid lexical+semantic retrieval is the root-cause fix for both.

**Decision.** Per-corpus **hybrid collections** `devrag_<corpus>_<dim>_h` (`CollectionNaming.hybrid`
— uniform naming, no legacy Quarkus exception on its hybrid cutover) carrying **named vectors**:
`dense` (cosine, same embedding text — `Document.getText()` — as the Spring AI path) + `sparse`
with **server-side `Modifier.Idf`**. The client emits a stateless `{tokenHash(u32) →
termFrequency}` bag (`common.sparse.SparseVectorEncoder`: `Locale.ROOT` lowercase → Unicode
letter/digit tokens → FNV-1a 32 over UTF-8) — **no corpus statistics, no two-pass ingest, no ONNX
model**; Qdrant supplies the BM25 document-frequency half. One query = two filtered prefetch legs
(`dense`, `sparse`, each `app.rag.hybrid.prefetch-limit` deep) fused **server-side with RRF**,
top-K cut only.

- **Ingest:** `VectorStoreWriter` stays the single write facade; `ingest.hybrid.enabled=true`
  routes it to `HybridUpsertWriter` — raw `upsertAsync` with the same deterministic point ids, the
  FULL payload (every metadata key + `doc_content`, byte-parity with Spring AI locked by
  `PayloadCodec` + `PayloadCodecParityTest`), so the `content_hash` idempotence pre-check works
  unchanged. A `@PostConstruct` guard requires the `_h` collection name and ensures the schema
  (failing loudly if `initialize-schema` mis-created a dense-only collection).
- **Retrieval:** `QdrantRetrievalService` branches per corpus on `app.rag.hybrid.corpora` — the
  serving flip. Hybrid corpora go through the raw Query API with a raw `Common.Filter` (same
  semantics as the dense `FilterExpressionBuilder` path: `character` match-any, scalar keyword EQ,
  AND-combined) and keep auto-relax (D12.3).
- **Threshold semantics change (deliberate):** RRF scores are rank-based ordinals, NOT cosine in
  [0,1] — `app.rag.similarity-threshold` does not apply to hybrid corpora; top-K is the only cut.
  This is the direct `search_docs` fix. The floor still gates dense corpora.
- **RRF, not DBSF:** rank-based fusion is score-scale-agnostic (cosine vs IDF-weighted dot need no
  normalization) and matches the existing multi-hop mental model. DBSF stays a parked config
  switch. App-side `RrfFuser` is unchanged — it fuses ACROSS multi-hop sub-queries; Qdrant fuses
  WITHIN one call; they stack.
- **Migration is blue-green:** re-ingest into `_h` → validate (recall diagnostic + manual
  `search_docs`) → flip `app.rag.hybrid.corpora` → retire the old collection. Live collections are
  never touched; downtime ≈ 0; storage transiently doubles. Drama first (worst recall, 7 files),
  then Quarkus, then cloud. Determinism contract: ingest and query MUST share
  `SparseVectorEncoder` byte-for-byte (divergence silently zeroes the sparse arm —
  `SparseVectorEncoderTest` pins the hash).

**Trade-offs accepted.**
- **Spring AI bypass on hybrid corpora** (its `QdrantVectorStore` is single-unnamed-dense-vector
  only, write and read): the raw `io.qdrant:client` surface on both paths — invariant 9 is amended
  (facade unchanged, internals branch), invariant 15 is untouched, embedding-provider swappability
  (invariant 2) is preserved (`EmbeddingModel` only).
- **Qdrant coupling:** server-side RRF + `Modifier.Idf` require Qdrant ≥ 1.10 (local pin v1.18;
  **verify the managed cloud cluster version before the cloud flip** — it is unpinned).
- **Re-ingest cost:** local corpora are free (Ollama bge-m3); the cloud re-ingest is ~$0.1 of
  OpenAI embeddings (~15k chunks). Query adds a second prefetch leg + fusion (mild latency) and
  sparse tokenization (negligible).
- **TF-only client vectors:** without corpus stats there is no BM25 length normalization /
  saturation — effectively TF×IDF. Acceptable for short, length-uniform speech/doc chunks; a
  length-normalized upgrade would require re-ingesting `_h`.

**Eval addenda (folded from the 2026-07-07 run review).** Arm prices are Anthropic **list** prices
(verified 2026-07-08); Sonnet 5's intro $2/$10 promo (through 2026-08-31) is deliberately ignored —
list prices don't drift. The Fable rows (0/38, 15/38 answered) are **output-parse artifacts**, not
capability — Fable narrates around the JSON envelope; they stay excluded from README claims until
the arm uses constrained/structured output. No Sonnet-5+RAG / Ollama-answer / OpenAI-answer arms:
Haiku+RAG already saturates the recall ceiling, so extra answer arms add cost, not insight —
re-test "cheap model saturates recall" only after the hybrid ceiling lands (this decision).
OpenAI's role stays embeddings-only. Opus4.8+RAG ≠ 100% cited-golden for the same recall-bound
reason — the motivation for this decision.

**Verification.** `ShakespeareEvalTest.retrievalRecallDiagnostic` now reports **dense vs hybrid**
recall@{8,20,40} side by side through the production retrieval path; `-Deval.hybrid=true` re-runs
the citation arms against `_h`. Expected: filtered recall and cited-golden move past the 79%
ceiling (lexical match on rare archaic tokens — "Frailty", "dagger" — catches semantic misses).
Results: `docs/experiments/hybrid-comparison-2026-07-08.md`.

**Measured (local drama, 2026-07-08) — and the amendment it forced.** Hybrid trades head
precision for tail recall: recall@8 **71% vs dense 79%** (RRF's equal rank-weighting lets the
noisy sparse arm dilute a strong dense head), but **89% @12 / 95% @16** vs dense's flat 79/87% —
crossover K=10, ceiling broken from K=12. The predicted "Frailty" lexical rescue actually
*worsened* (7→12; TF on common question tokens outweighed one "frailty" occurrence) — the real
winners were deep semantic misses with distinctive tokens (26→5, 22→3, missing→37). Consequence:
**`app.rag.hybrid.min-top-k: 12`** — hybrid corpora get a retrieval-depth floor (smaller caller
topKs are raised), shipped with the serving flip; the answer path pays ~4 extra chunks of context
on hybrid corpora. A weighted-fusion or rerank-on-fused-pool stage (ROADMAP) is the future lever
if the head loss ever matters at K=12. **Citation arms at the floor (same day): recall@K 76–79% →
89% (= the diagnostic's hybrid@12), cited-golden haiku 74→84% / opus 76→87%, citation-acc ~flat
(opus 97→97) — correctness moved, grounding didn't: the recall-bound thesis measured end-to-end
(`shakespeare-2026-07-08.md`).**

### Parked (D3 remainder)
Cross-source loaders; DBSF fusion; BM25 length-normalization (requires client-side doc-length
stats + `_h` re-ingest); reranker on the fused pool (ROADMAP).

**Alternatives considered (kept).**
- **One shared collection with a `corpus` metadata tag** instead of per-corpus collections — reject. Dims are collection-locked anyway (ADR-003), and a hard collection boundary is a stronger isolation guarantee than a soft payload filter (D8.2).

**Cross-references.** ADR-002 (Quarkus becomes `CorpusSource` impl #1 and the measurement corpus); ADR-003 (embedding provider + dim-namespaced collections, extended to corpus+dim); ADR-007 (`VectorStore` abstraction — dense loaders write through `VectorStore.add`; hybrid collections take the D3 raw-upsert exception inside the same facade, invariant 9); ADR-009 (citation grounding); ADR-010 (`retrieval` owns the only `VectorStore`, invariant 15); ADR-013 (routing seam — the filter rides the same `Query.context()` channel); ADR-014 (multi-hop composes with the filter unchanged; app-side RRF stacks with D3's in-call RRF).

**Consequences.**
- **The pipeline generalizes.** A new corpus = a new `CorpusSource` impl + a namespaced collection; nothing downstream of the loader changes.
- **Two public corpora from one repo** (Quarkus + Folger).
- **`sensitivity` schema lands Day 8**, so the Day-12 filter needs no re-ingestion.
- **Filtered retrieval** is a retrieve-time parameter on the existing seam — no new retriever, no module-boundary violation.
- **Hybrid retrieval (D3, accepted 2026-07-08)** lifts the recall-bound correctness ceiling: blue-green `_h` collections, raw-client write/read behind the same facades, RRF-fused dense+sparse — dense corpora and the Spring AI path are untouched until each corpus's flip.
- **Parked:** cross-source loaders, DBSF, BM25 length-normalization (D3 remainder).
