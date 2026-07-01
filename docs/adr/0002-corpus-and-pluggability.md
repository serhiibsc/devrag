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
A `Document.metadata` key `sensitivity: high | low` lands **Day 8** as part of the chunk schema (invariant 8: metadata schema lives in `Document.metadata`, documented in DESIGN.md). It is dual-purpose: (1) a value that can gate what is surfaced; (2) a **retrieval filter input** — Qdrant payload filtering (D12.3) can include/exclude by sensitivity. The schema lands Day 8 even though filter wiring lands Day 12, so adding the filter later requires **no re-ingestion**. All current corpora are `sensitivity="low"`.

### D12.3 — Metadata-filtered retrieval
The retriever gains Qdrant **native payload filtering** exposed through the `DocumentRetriever`: `sensitivity` (and, designed-in, a date-range/temporal axis). It composes on existing seams — the filter is a retrieve-time parameter carried on `Query.context()` (ADR-013's channel), read by the Day-5 inner retriever and applied as a Qdrant filter; the Day-6 multi-hop wrapper (ADR-014) is unaffected because each sub-query inherits the same context. The `retrieval` module (ADR-010) still owns the only `VectorStore` reference — the filter is built there, not in `agent`. Rejected: a post-retrieval Java predicate — native payload filtering pushes the predicate into the vector search (correct top-k *under* the filter); post-filtering discards candidates after top-k and silently under-retrieves.

**Update — filter UX direction (planned, tracked in ROADMAP).** The typed `FilterSpec` is the right retrieval *primitive* (recall ~13%→~79% for ambiguous single-speaker drama queries, D12.6), but exposing it as a **manual, persistent UI control** is wrong: it burdens the user, is redundant when semantic search already isolates the speaker, and **persists across turns and silently starves follow-ups** — verified: "Polonius's advice to Laertes" answers with *or* without the filter, but the follow-up "what was the result of their conversation" **REFUSES** with a stale POLONIUS filter and **ANSWERS** without it (the contextualizer resolved the anaphora correctly; the stale filter, not memory, was the failure). Direction: **infer the `FilterSpec` from the NL query per-turn** (same LLM-classifier pattern as `CorpusRouter` / `QueryContextualizer`), surface it in the "Interpreted as…" chip ("searching POLONIUS's speeches"), demote the dropdown to an optional override, and **auto-relax** (retry unfiltered) when a filtered retrieval returns empty. Conversation / multi-person questions infer *no* filter → broad retrieval.

### D12.6 — Second **public** corpus (Folger Shakespeare) + query-time corpus selection
A second public corpus validates the D8.1 seam once more — a genuinely different source format (TEI XML) and a query-time **selector + filter**.

- **Commit-not-fetch.** The 7 Folger play files (Hamlet, Macbeth, Romeo & Juliet, A Midsummer Night's Dream, The Merchant of Venice, The Taming of the Shrew, Othello) are committed under `data/folger/` with CC BY-NC 3.0 attribution (`data/folger/ATTRIBUTION.md`). Small (7 files), the license permits redistribution, and committing makes the build reproducible and network-free at deploy.
- **Loader.** `FolgerXmlCorpusSource` (another `CorpusSource` impl, `@Profile({"produce","consume"})`) parses each `<sp>` speech with namespace-aware StAX (no regex; DTD/external entities disabled — XXE-hard). Metadata per doc: `character`, `act`, `scene`, `play`, `line_type`, `ftln_start`, `source` (Folger play URL), `sensitivity="low"`, `title`. **`ftln_start`** is the speech-head Folger Through Line Number — a stable, verifiable citation anchor surfaced through `Citation.ftln` (server-hydrated, invariant 14).
- **Collection-per-corpus.** `CollectionNaming.of("drama", 1024)` → `devrag_drama_1024` (D8.2 corpus+dim namespacing), indexed with the **same** local Ollama `bge-m3` (1024d) as the Quarkus public corpus. `retrieval.internal.CorpusVectorStores` is the per-corpus registry that builds + caches the manually-constructed `QdrantVectorStore` (and calls `afterPropertiesSet()` to create the collection) — still the only `VectorStore` owner (invariant 15).
- **Query-time selector + filter (realizes D2).** The corpus id rides `CorpusKeys.CTX_CORPUS` and the typed `FilterSpec(character, act, scene, sensitivity)` rides `CorpusKeys.CTX_FILTER` on the same `Query.context()` channel as `routing.*` (ADR-013) — so multi-hop (ADR-014) inherits both for free. `FilterSpec → Filter.Expression` is built inside `retrieval` via `FilterExpressionBuilder` (String EQ → `matchKeyword`).
- **`CorpusRouter` ("auto").** When the corpus is unpinned, a Haiku classifier (mirroring the broad-vs-specific `QueryClassifier`) picks one of the routable corpora — the kernel of federated retrieval. Precedence mirrors topK: an explicit corpus skips the router; router-disabled → `CorpusIds.DEFAULT`; a parse failure fails safe to `DEFAULT`.
- **D2 numeric-EQ caveat.** `FilterExpressionBuilder` String EQ maps to `matchKeyword` (used for `character`/`act`/`scene`); **numeric EQ is rejected for non-integral values**, so a future date-range filter must use `GTE`/`LTE` range, never numeric EQ. `ftln_start` is stored numeric (range-capable) but is *not* an EQ filter axis today.
- **Eval.** A deterministic citation/cost eval (ADR-018-style harness, `docs/eval/shakespeare.yaml`, 38 question→`(play, FTLN)` pairs) scores each arm's cited line against the committed TEI ground truth (`FtlnIndex`) — no LLM judge. Result (`docs/experiments/shakespeare-2026-06-29.md`, 3 arms): a cheap model + RAG (Haiku) is **citation-accurate 82%** vs the frontier-alone baseline's (Sonnet) **3%** (Δ +79 pp), at comparable cost. Both models *know* the lines (**quote-real 82% / 87%**) — only RAG can *cite* them. Findings:
  - **Retrieval is the whole game.** Semantic-only recall@8 over Early-Modern verse is ~13%; the `character` metadata filter (the real UI workflow) lifts it to **~79%@8** (97%@40). That filter, not the answer model, is what makes drama RAG work — quantified by a free no-LLM recall probe.
  - **Grounding vs correctness are different axes.** *citation-acc* (cited a real speech containing its quote — anti-fabrication) can exceed golden-recall and is solved by RAG. *cited-golden* (the exact expected speech — correctness) is **retrieval-bound** (~76%, ceiling = recall 79%). The next lever for correctness is **hybrid BM25 + vector** (parked D3): a lexical match on rare tokens ("Frailty", "dagger") catches semantic misses. Prompt/topK tuning is exhausted; recall is the bound.
  - **The expensive model buys grounding, not correctness.** Opus + RAG hits **100% citation-acc / 100% quote-real** (never fabricates) but the **same 76% cited-golden** as Haiku — at **~6× the cost**. Correctness is recall-bound, and the cheap model already saturates it: you need *better retrieval*, not a bigger answer model.

### Parked (D3)
Hybrid vector + BM25 (Qdrant native) and cross-source loaders. Tracked in the deferred list.

**Alternatives considered (kept).**
- **One shared collection with a `corpus` metadata tag** instead of per-corpus collections — reject. Dims are collection-locked anyway (ADR-003), and a hard collection boundary is a stronger isolation guarantee than a soft payload filter (D8.2).

**Cross-references.** ADR-002 (Quarkus becomes `CorpusSource` impl #1 and the measurement corpus); ADR-003 (embedding provider + dim-namespaced collections, extended to corpus+dim); ADR-007 (`VectorStore` abstraction — every loader writes through `VectorStore.add`, invariant 9); ADR-009 (citation grounding); ADR-010 (`retrieval` owns the only `VectorStore`, invariant 15); ADR-013 (routing seam — the filter rides the same `Query.context()` channel); ADR-014 (multi-hop composes with the filter unchanged).

**Consequences.**
- **The pipeline generalizes.** A new corpus = a new `CorpusSource` impl + a namespaced collection; nothing downstream of the loader changes.
- **Two public corpora from one repo** (Quarkus + Folger).
- **`sensitivity` schema lands Day 8**, so the Day-12 filter needs no re-ingestion.
- **Filtered retrieval** is a retrieve-time parameter on the existing seam — no new retriever, no module-boundary violation.
- **Parked:** BM25 hybrid, cross-source loaders (D3).
