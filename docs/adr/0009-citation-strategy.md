# ADR-009 — Citation strategy

**Status:** Accepted (amended Day 4)
**Date:** Day 3

## Context
The LLM must attribute each claim to its source excerpt without inventing URLs,
section anchors, or any other metadata. Citations must be verifiable against the
actually-retrieved documents, and the numbers a user sees inline in the answer must
match the "Sources" footer.

## Decision

### D9.1 — Structured output
The LLM returns structured JSON via Spring AI `BeanOutputConverter<LlmRagAnswer>`:
`{ answer, citedSourceIndices }`. No free-form citation text.

### D9.2 — Server-side hydration (invariant #14)
The LLM returns only text + source indices. The server hydrates `Citation` records
(title, section, URL, snippet, score) from the retrieved `Document`s. The LLM never
emits URLs/sections/metadata, so it cannot fabricate them.

### D9.3 — 1-based source indices (Day-4 amendment)
Excerpts are presented to the LLM 1-based (`[1] …`, `[2] …`). The LLM echoes the same
1-based indices in `citedSourceIndices` **and** as inline `[n]` markers in the `answer`
body. The server maps index `n → documents.get(n - 1)`; bounds are
`1 ≤ n ≤ |retrieved sources|`, and out-of-range indices are dropped with a WARN.
`Citation.id` was already 1-based, so this is **internal-only — no wire-contract impact**
(REST `/api/query` and MCP `answer_question` response shapes are unchanged; only the
inline markers in the answer body are new).

Consequence: one numbering base is shared by presentation, `citedSourceIndices`, and the
inline markers, so the inline `[n]` always line up with the footer.

## Alternatives considered
- **Keep internals 0-based, rewrite `[k]→[k+1]` in the answer body server-side** —
  rejected: fragile string transform that would corrupt legitimate `[0]` in code snippets.
- **Two bases (0-based `citedSourceIndices`, 1-based inline markers)** — rejected: forces
  the LLM to track two conventions simultaneously; error-prone.
