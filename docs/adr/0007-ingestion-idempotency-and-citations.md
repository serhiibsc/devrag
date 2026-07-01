# Ingestion Idempotency and Citations

_Consolidates ADR-008 (idempotency-strategy) + ADR-009 (citation-strategy)._

## ADR-008 — Idempotency Strategy: Deterministic IDs + Qdrant Pre-Check

**Status:** Accepted (Day 2)

**Context.** The async ingestion path uses at-least-once Kafka delivery. A producer re-run (re-ingest) or a consumer retry after partial failure must not double-embed chunks, which would waste OpenAI budget and pollute the vector index with duplicates.

**Decision.** Three-layer idempotency:
1. **Deterministic point ID** — `chunk_id = SHA-256(file_path + ":" + chunk_index)` truncated to 128 bits, formatted as UUID. The same source file at the same position always produces the same ID across runs.
2. **Qdrant pre-check** — `EmbeddingService.exists(chunkId)` calls `QdrantClient.retrieveAsync()` with the point ID before embedding. If the point exists, embedding is skipped.
3. **Kafka `enable.idempotence=true` + `acks=all`** — prevents duplicate messages from producer retries at the broker level.

The combination achieves effectively exactly-once semantics: producer retry → deduplicated by Kafka idempotence; consumer retry (Resilience4j) → deduplicated by Qdrant pre-check before the embedding call; full re-run → deduplicated by Qdrant pre-check.

**Consequences.**
- Re-runs are cheap: a full re-ingest over an already-indexed corpus costs only Qdrant point-lookup round-trips (no OpenAI calls).
- The pre-check adds one gRPC call per chunk on re-runs; with ~5000 chunks this is negligible.
- `Document.id` = `chunk_id` = the Qdrant point ID — a single identifier flows through the entire pipeline, easing debugging.
- Qdrant upsert semantics mean a re-embedded chunk (if pre-check is bypassed) overwrites cleanly rather than duplicating.

**Amendment 2026-05-25.** Switched from SHA-256-based IDs to JDK's UUID v3 (MD5) during Day 2 implementation. Rationale: (a) Qdrant point IDs require UUID format — SHA-256 needed extra encoding/truncation; (b) JDK-native, drops custom hashing code; (c) collision resistance ample for a ~10k-chunk corpus. Cryptographic strength is not a requirement for ID generation.

## ADR-009 — Citation strategy

**Status:** Accepted (amended Day 4; citation deep-link URLs added) — Day 3

**Context.** The LLM must attribute each claim to its source excerpt without inventing URLs, section anchors, or any other metadata. Citations must be verifiable against the actually-retrieved documents, and the numbers a user sees inline in the answer must match the "Sources" footer.

**Decision.**

### D9.1 — Structured output
The LLM returns structured JSON via Spring AI `BeanOutputConverter<LlmRagAnswer>`: `{ answer, citedSourceIndices }`. No free-form citation text.

### D9.2 — Server-side hydration (invariant #14)
The LLM returns only text + source indices. The server hydrates `Citation` records (title, section, URL, snippet, score) from the retrieved `Document`s. The LLM never emits URLs/sections/metadata, so it cannot fabricate them.

### D9.3 — 1-based source indices (Day-4 amendment)
Excerpts are presented to the LLM 1-based (`[1] …`, `[2] …`). The LLM echoes the same 1-based indices in `citedSourceIndices` **and** as inline `[n]` markers in the `answer` body. The server maps index `n → documents.get(n - 1)`; bounds are `1 ≤ n ≤ |retrieved sources|`, and out-of-range indices are dropped with a WARN. `Citation.id` was already 1-based, so this is **internal-only — no wire-contract impact** (REST `/api/query` and MCP `answer_question` response shapes are unchanged; only the inline markers in the answer body are new). One numbering base is shared by presentation, `citedSourceIndices`, and the inline markers, so the inline `[n]` always line up with the footer.

### D9.4 — Citation deep-link URLs: precise primary + graceful fallback (per corpus)
A citation's `url` is built server-side from the chunk's `source` metadata, then made **line-precise** by appending a browser **text fragment** (`#:~:text=<phrase>`, the URL Text Directive). The phrase is the longest verbatim run shared between the answer and the cited chunk — computed at hydration (the server holds both the answer text and the chunk text), so no model/prompt change and no re-ingest. Chrome/Edge/Safari scroll to **and highlight** the exact line; a browser that doesn't support the directive, or a page whose rendered text differs, ignores it and falls back to the element anchor. **Both corpora carry a main (text fragment) + fallback (anchor):**

| Corpus | Fallback anchor (element) | Primary (anchor + text fragment) |
|---|---|---|
| Folger (drama) | per-line `…/read/<act>/<scene>/#line-<a.s.l>` → scene → play page | `…#line-<a.s.l>:~:text=<phrase>` |
| Quarkus (docs) | GitHub `…/<file>.adoc#<section-slug>` → file | `…#<section-slug>:~:text=<phrase>` |

The fallback degrades by **specificity**, so a citation is never worse than today: a missed fragment still lands on the line (Folger) or section (Quarkus), and a missing anchor still lands on the file/page. The text fragment is more precise than any anchor (highlights the phrase, not just the section), which is why the GitHub `#section` anchor is the *fallback*, not the primary.

**Status:** shipped — the Folger per-line anchor (`FolgerTeiParser`, `8c94abc`), phrase-precise text fragments for both corpora (`1e622c8`), and the Quarkus `#section` anchors (`62b3832`).

### D9.5 — Drama: two citation links (speech vs exact), not one combined URL
The single-URL form of D9.4 (`#line-<a.s.l>:~:text=<phrase>`) has two limits on the Folger reader, both a consequence of one `<sp>` = one chunk: (a) `ftln_start` / `#line-` is the **speech-head** line, not the quoted line — for a multi-line speech (most of them) the quote sits several lines below the anchor (e.g. the dagger soliloquy: anchor `2.1.42`, "dagger of the mind" at `2.1.50`); (b) the browser text fragment and Folger's own line-highlight JS **cannot co-render** — the browser wins the initial scroll to `:~:text=`, and Folger's yellow line-highlight only fires on a later hashchange. The two mechanisms only coexist as **separate** URLs.

**Decision.** Drama citations expose **two links**, each a clean single-mechanism URL:
- **"Speech start"** — `…/read/<act>/<scene>/#line-<speech-head>` (no fragment) → Folger's native scroll + line highlight; for reading the whole speech in context / going deeper.
- **"Exact match"** — `…/read/<act>/<scene>/#:~:text=<phrase>` (no line anchor) → the browser scrolls to + highlights the exact quoted phrase; the proof.

Both are derived at hydration from data already on hand — the stored `source` anchor + the query-time text fragment — so **no re-ingest and no model/prompt change**. Framed for the user as *read-in-context* vs *verify-the-quote*; which one people actually use is a UX question left to observation (future AB test). Quarkus keeps its single link (`#section:~:text=` — GitHub has no competing highlighter, so both coexist in one URL fine).

**Deferred (AB-testable upgrade to the "Exact" link).** A **line-accurate** `#line-<quoted-line>` anchor: capture every `<milestone unit="ftln">` offset within a speech into a per-line index in chunk metadata, then floor-look-up the matched phrase's char offset (already computed by `TextFragment`) to the exact line. This upgrades "Exact match" from a browser phrase-highlight (violet) to Folger's **native line highlight** (yellow) on the exact line — at the cost of a new metadata field + a **drama re-ingest**. Deferred; compare against the text-fragment version before committing.

**Alternatives considered (kept).**
- **Keep internals 0-based, rewrite `[k]→[k+1]` in the answer body server-side** — reject: fragile string transform that would corrupt legitimate `[0]` in code snippets.
- **Two bases (0-based `citedSourceIndices`, 1-based inline markers)** — reject: forces the LLM to track two conventions simultaneously; error-prone.
