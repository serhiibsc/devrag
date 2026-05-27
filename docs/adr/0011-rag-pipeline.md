# ADR-011 — RAG Pipeline Implementation

**Status:** Accepted
**Date:** Day 3

## Context

Day 3 wires the baseline RAG flow: retrieval → context-augmented LLM call → server-hydrated citations. Spring AI 2.0.0-M7 ships `spring-ai-rag` (separate artifact from the model starters) with `RetrievalAugmentationAdvisor` (RAA) — the canonical advisor-based RAG pattern — plus building blocks `DocumentRetriever`, `QueryAugmenter`, and `Query`. Multiple alternatives existed (imperative retrieval, hand-rolled prompt templating, citation as full LLM-returned objects). We made five decisions during implementation.

## Decision

### a) Advisor over imperative

RAG is wired via `RetrievalAugmentationAdvisor` applied as `.advisors(ragAdvisor)` on the `ChatClient`, not by calling `retrievalService.retrieve(...)` directly in `RagService`. This is the canonical Spring AI 2.0 pattern and produces a uniform substrate for Days 4–6: MCP tool methods, query routing, and multi-hop retrieval will all be advisor compositions on the same `ChatClient`.

### b) Structured output with index-only citations

`BeanOutputConverter<LlmRagAnswer>` parses the LLM's JSON response. `LlmRagAnswer` carries only `answer: String` and `citedSourceIndices: List<Integer>` — never URLs, titles, or any metadata. `Citation` records are hydrated server-side from the retrieved `Document` list by `CitationHydrator`, mapping integer indices to their corresponding doc's metadata.

**Consequence:** the LLM cannot invent or paraphrase URLs, file paths, or quarkus_ref values. Out-of-range or duplicate indices are dropped with a WARN log.

### c) ContextualQueryAugmenter with allowEmptyContext + indexed documentFormatter

The advisor uses `ContextualQueryAugmenter` with two customizations:
- `allowEmptyContext(true)` — when retrieval returns zero chunks, RAA forwards the empty result to the LLM rather than short-circuiting. The system prompt instructs the LLM to respond with the canonical "The provided Quarkus documentation does not cover this topic.", giving callers a deterministic out-of-scope answer instead of an exception.
- Custom `documentFormatter` that prefixes each doc with its 1-based index `[1]`, `[2]`, ... — without these indices the LLM cannot reliably populate `citedSourceIndices` or place inline `[n]` markers in the answer body (see ADR-009 D9.3). The default formatter concatenates docs without index markers.

### d) System prompt via String.replace, not PromptTemplate

`RagService.renderSystemPrompt(formatInstructions)` uses `String.replace("{format}", formatInstructions)` instead of `PromptTemplate`. `PromptTemplate`'s `{var}` substitution syntax collides with `BeanOutputConverter.getFormat()`, which emits a JSON schema string containing literal `{` and `}` characters that the template engine would parse as variables. `String.replace` avoids the escape-quoting tax for a single substitution.

### e) CitationHydrator over Document, not RetrievedChunk

`CitationHydrator.hydrate(indices, documents)` accepts `List<org.springframework.ai.document.Document>` directly. Documents flow back to `RagService` via `ChatResponse.getMetadata().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT)` (key value: `"rag_document_context"`). Aligns with invariant 8 ("Chunks are `Document`. No custom Chunk type.") and removes a pointless Document → RetrievedChunk → Document conversion.

## Consequences

- Day 4 MCP tools, Day 5 query router, and Day 6 multi-hop fusion can layer additional advisors on the same `ChatClient` without re-implementing retrieval orchestration.
- `RagService` becomes ~120 lines: configure prompt, call advised `ChatClient`, parse, hydrate. No retrieval timing/control logic — those are RAA internals.
- Splitting retrieval-time vs LLM-time stopwatch metrics is no longer possible without instrumenting advisor chain internals; `retrievalMs` now records the full advised call duration and `llmMs` records post-processing (parse + hydration). Field names preserved for API stability; semantics noted in `RagService`.
- The structured-output contract (`LlmRagAnswer`) is the public LLM I/O schema for the project. Any future agent layer additions (router, decomposer) must keep `citedSourceIndices` semantics intact so `CitationHydrator` continues to work.
- Graceful degradation: if the LLM returns malformed JSON, `RagService` falls back to `answer = rawResponse, citations = []` and appends `"structured-output-parse-failed"` to `metadata.warnings`. The API stays 200; clients can detect the warning.
