# ADR-017 — Pluggable corpus (`CorpusSource`), multi-corpus, sensitivity tags, filtered retrieval (Day 8 + Day 12)

**Status:** Accepted
**Date:** Day 8 (`CorpusSource` seam + sensitivity schema) → Day 12 (second corpus, filtered
retrieval, MCP-over-personal)

## Context
ADR-002 locked a single corpus: Quarkus AsciiDoc, parsed via asciidoctorj. The ingestion
pipeline is corpus-specific only at its head (the AsciiDoc loader) and generic from chunking
onward (`TokenTextSplitter` → deterministic chunk ids → embed → `VectorStore.add`).

The project's spine is now eval / measurement (ADR-018): **Quarkus becomes the measurement
corpus**. To prove the architecture generalizes — and to support a second, private corpus —
the loader head must become pluggable. This ADR extracts a `CorpusSource` seam (Day 8), then
builds a second corpus and metadata-filtered retrieval over it (Day 12).

**Two-artifact framing.** The same codebase yields two artifacts:
- **DevRAG-public** — Quarkus corpus, eval lab, public repo, Cloud Run, Loom. Everything public.
- **DevRAG-personal** — a private, **local-only** corpus (e.g. an exported personal knowledge
  base). Never committed, never deployed to cloud, never in the Loom.

The personal corpus is documented here **architecturally** — privacy / local-first posture and
sensitivity tagging. No real personal data categories are enumerated in this (public) document;
that is itself a decision (D12.1).

## Decision

### D8.1 — `CorpusSource` loader abstraction (the seam)
A `CorpusSource` interface in the `ingestion` module is the pluggable head: it yields raw corpus
documents (source text + metadata — source id, url/section where applicable, `sensitivity`) for
the rest of the pipeline to consume unchanged. The Quarkus AsciiDoc loader (ADR-002:
asciidoctorj → Jsoup) becomes **impl #1**. A Notion-export loader is **impl #2**, designed-in
now and built Day 12 (D12.2). Everything downstream of the loader — chunking, deterministic
chunk ids (ADR-008), Resilience4j embedding, `VectorStore.add` (ADR-007) — is corpus-agnostic
and shared. One pipeline, swappable head.

### D8.2 — Collections namespaced per corpus **and** per dim
ADR-003 namespaced Qdrant collections by embedding dim (`devrag_oai_1536`, `devrag_bge_384`)
because vector dims are collection-locked. This ADR extends the namespace key to include the
**corpus**: Quarkus → `devrag_oai_1536` (name kept for stability per ADR-003), personal →
`devrag_self_384` (local Ollama all-minilm, 384-dim). Corpus identity is now part of the collection key, so a query targets
exactly one corpus and the two never bleed across the vector store — a hard isolation boundary,
not a soft tag.

### D8.3 — `sensitivity` metadata key (security boundary **and** retrieval filter)
A new `Document.metadata` key `sensitivity: high | low` lands **Day 8** as part of the chunk
schema (invariant 8: metadata schema lives in `Document.metadata`, documented in DESIGN.md). It
is dual-purpose: (1) a **security boundary** — the value gates what may be surfaced and where;
(2) a **retrieval filter input** — Qdrant payload filtering (D12.3) can include/exclude by
sensitivity. The schema lands Day 8 even though the filter wiring lands Day 12, so adding the
filter later requires **no re-ingestion**.

### D12.1 — Two-artifact split: public vs personal, one codebase
DevRAG-public and DevRAG-personal are the **same code** under different corpora + profiles, not
a fork. The personal corpus is local-only: indexed with **local Ollama all-minilm (384-dim)** so
text never leaves the machine at index time (ADR-003's swappable `EmbeddingModel`); never committed
(`.gitignore`), never deployed to cloud (deploy scope), never in the Loom. The split is enforced
by configuration / profile + ignore rules + deploy scope. Documenting the personal corpus only
*architecturally* (no real data categories) is part of this decision — the public docs describe
the privacy machinery, not the contents. The personal corpus trades embedding strength for
privacy (local-first) and leans on D2 metadata filtering (D12.3) — and parked-D3 hybrid search —
rather than a larger or cloud embedder.

### D12.2 — Notion-export loader (local-only), `CorpusSource` impl #2
The second `CorpusSource` impl reads a local export of a personal knowledge base. It runs only
on the `local` profile; its collection (`devrag_self_384`) is never provisioned in cloud. This
validates the D8.1 seam against a genuinely different source format **and** a genuinely
different privacy posture — the real test of the abstraction.

### D12.3 — Metadata-filtered retrieval: temporal + sensitivity
The retriever gains Qdrant **native payload filtering** exposed through the `DocumentRetriever`:
date-range (temporal) + `sensitivity`. It composes on the existing seams — the filter is a
retrieve-time parameter carried on `Query.context()` (ADR-013's `routing.*` channel), read by
the Day-5 inner retriever and applied as a Qdrant filter; the Day-6 multi-hop wrapper (ADR-014)
is unaffected because each sub-query inherits the same context. The `sensitivity` schema lands
Day 8 (D8.3); the **date-range** filter lands Day 12. The `retrieval` module (ADR-010) still
owns the only `VectorStore` reference — the filter is built there, not in `agent`.

### D12.4 — MCP over the personal corpus
MCP tools can target the personal collection (`local` profile only); multi-hop (ADR-014) works
over it unchanged. MCP statelessness (ADR-004; invariants 1 and 7) is preserved — pointing a
stateless tool at a different collection changes the **data source**, not the contract. No
memory, no session, regardless of corpus.

### D12.5 — `surface-and-cite` for sensitive content
Design principle for sensitive content: **surface-and-cite** — return retrieved text + server-
hydrated citations (ADR-009 grounding), and never editorialize, diagnose, or infer beyond the
sources. This is ADR-009's index-only-citation contract applied with extra discipline to the
personal corpus: the model summarizes and cites; it does not advise.

### Parked (D3 — "Day next", tracked in the deferred list)
Hybrid vector + BM25 (Qdrant native), a local chat LLM for fully-private *generation*,
cross-source loaders, and a high-sensitivity longitudinal corpus. Day 12 keeps generation as-is
(only index-time embeddings are local); fully-private generation is parked.

## Alternatives considered
- **Fork the repo for the personal corpus** — reject. Two codebases diverge; the `CorpusSource`
  seam (D8.1) + profiles give one codebase, two artifacts (D12.1).
- **Commit / deploy the personal corpus** — reject. Privacy / local-first is the whole point;
  git and cloud are the exact boundaries it must never cross.
- **One shared collection with a `corpus` metadata tag** instead of per-corpus collections —
  reject. Dims are collection-locked anyway (ADR-003), and a hard collection boundary is a
  stronger isolation guarantee for a privacy-sensitive corpus than a soft payload filter (D8.2).
- **Cloud LLM for personal *generation* now** — park (D3). Index-time embeddings go local
  (Ollama) Day 12; a fully-private local generation LLM is parked, not adopted.
- **Post-retrieval Java predicate** instead of Qdrant native filtering — reject. Native payload
  filtering pushes the predicate into the vector search (correct top-k *under* the filter);
  post-filtering discards candidates after top-k and silently under-retrieves (D12.3).
- **Enumerate real personal data categories in these docs** — reject. Document the privacy
  architecture generically; naming categories in a public repo defeats the local-first posture
  (D12.1).

## Cross-references
- **ADR-002** — Quarkus AsciiDoc corpus; becomes `CorpusSource` impl #1 and the
  eval / measurement corpus (ADR-018).
- **ADR-003** — embedding provider + dim-namespaced collections; extended to corpus+dim
  namespacing (D8.2); the personal corpus uses local Ollama at index time (D12.1).
- **ADR-007** — `VectorStore` abstraction; every loader writes through `VectorStore.add`
  unchanged (invariant 9).
- **ADR-009** — citation grounding; `surface-and-cite` (D12.5) is ADR-009 applied to sensitive
  content.
- **ADR-010** — `retrieval` module boundary; the payload filter is built inside `retrieval`,
  which still owns the only `VectorStore` reference (invariant 15).
- **ADR-013** — routing seam; the metadata filter rides the same `Query.context()` channel.
- **ADR-014** — multi-hop; works over the personal corpus and composes with the filter unchanged.

## Consequences
- **The pipeline generalizes.** A new corpus = a new `CorpusSource` impl + a namespaced
  collection; nothing downstream of the loader changes.
- **Two artifacts from one repo.** The personal one never touches git or cloud (enforced by
  ignore rules + profile + deploy scope), and is documented only architecturally.
- **`sensitivity` schema lands Day 8**, so the Day-12 filter needs no re-ingestion.
- **Filtered retrieval (temporal + sensitivity)** is a retrieve-time parameter on the existing
  seam — no new retriever, no module-boundary violation.
- **Personal-corpus answers are `surface-and-cite` only** — no diagnosis or editorializing.
- **Parked:** BM25 hybrid, local generation LLM, cross-source loaders, longitudinal
  high-sensitivity corpus (D3 — tracked in CLAUDE.md §12).
