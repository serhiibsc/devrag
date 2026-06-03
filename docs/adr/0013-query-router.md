# ADR-013 — Query router via advisor-context (Day 5)

**Status:** Accepted
**Date:** Day 5

## Context
Day 5 adds query-class-aware retrieval: broad queries should get more chunks, specific
ones fewer. The pre-Day-5 retriever was a single bean using a fixed `app.rag.top-k`,
ignoring the validated `QueryRequest.topK` field (Day-4 deferral). We needed a way for
a routing decision made on the request thread to reach the document retriever — which
runs on RAA's own `ai-advisor-N` executor — without per-request advisor reconstruction,
request-scoped beans, or thread-locals.

ADR-011 already locks the broader RAG pipeline (RAA over manual retrieval, structured
output, server-side citation hydration). This ADR locks the *router*: how it gets
classified, how the decision flows to the retriever, how it lights up logs, and what
parts of the API are public contract.

## Decision

### D13.1 — Write-time precedence resolution via advisor context
`PreRetrievalClassificationAdvisor implements BaseAdvisor` runs *before* RAA (`order = -100`, RAA's is
`0`). In `before()` it writes the resolved `topK` into `ChatClientRequest.context()` and
RAA propagates that map onto `Query.context()` (verified in M8 source:
`RetrievalAugmentationAdvisor.before` line 108 → 115). The retriever reads from
`query.context()` at retrieve-time. Single seam, no auxiliary state.

Three-branch precedence at write-time:
1. `app.rag.router.enabled=false` → stamp `routing.source=default`; no classification.
2. Caller already wrote `routing.topK` (REST/MCP pre-population for explicit `topK`) →
   stamp `routing.source=explicit`; skip the classifier call.
3. Otherwise → call `QueryClassifier` (Haiku 4.5 via `@Qualifier("classifier")`),
   resolve `topK` from the label, write
   `routing.topK` / `routing.label` / `routing.source=router`.

Defaults: `app.rag.router.top-k.broad=10`, `.specific=3`, `enabled=true`.

### D13.2 — Single `DocumentRetriever` bean, read-time topK
`RetrievalServiceDocumentRetriever` stays a singleton with a constructor `defaultTopK`
(`app.rag.top-k`, default `5`). `retrieve(Query)` reads `routing.topK` from
`query.context()`; missing key OR non-`Integer` value falls back to `defaultTopK` —
defensive, never throws. This is the **only** place `topK` is consulted at read-time.

Consequence: per-request advisor reconstruction, request-scoped beans, and thread-locals
were all rejected. The advisor-context seam is Spring AI's native mechanism for
inter-advisor coordination and we use exactly that.

### D13.3 — `RoutingKeys` named-interface
The six string keys (`routing.topK` / `.label` / `.source` plus `explicit`/`router`/
`default` values) live in a public `com.devrag.agent.RoutingKeys` final class. Module
boundary: `PreRetrievalClassificationAdvisor` is in `com.devrag.agent.internal` and Modulith blocks
cross-module references to `internal` types. `DevRagApplication` (root package) needs
the keys for `ContextRegistry` registration — extracting them to the agent's
named-interface package makes them accessible without piercing the boundary.

Consequence: single source of truth. The `routing.*` namespace is public contract;
renames touch consumers in three places (advisor, retriever, app entrypoint) plus
`RagService`'s explicit pre-population.

### D13.4 — `ContextRegistry` registration of `routing.*` keys (Day-3 propagation is not free)
`Hooks.enableAutomaticContextPropagation()` (Day 3) does **not** propagate arbitrary
MDC keys — only those explicitly registered via `ContextRegistry.registerThreadLocalAccessor`.
Day 3 registered `correlationId` only; Day 5 extends `DevRagApplication.main()` to
register `routing.topK`, `routing.label`, `routing.source` via a small helper. Without
this, the MDC values stay on the request thread and the `ai-advisor-N` retrieval log
line is missing the routing decision — defeating the verification grep.

### D13.5 — MDC enrichment + per-request cleanup in `after()`
The advisor mirrors its context writes to MDC inside `before()` (so the same values
appear in logs). Tomcat threads are pooled and `CorrelationIdFilter` only clears
`correlationId` — the `routing.*` MDC entries would leak into the next request on
the same thread without explicit cleanup. `after()` does `MDC.remove(...)` for the
three keys.

Consequence: log lines emitted *inside* the advisor chain carry the routing decision;
the post-chain summary log line (`RagService.answer queryId=…`) has empty
`routing.*` because cleanup already ran. Acceptable; flipping cleanup to a filter's
`finally` would extend the visibility window if desired later.

Logback pattern (`!cloud & !mcp-stdio` and `mcp-stdio` blocks) was extended to render
the keys: `[corr=%X{correlationId:-} src=%X{routing.source:-} label=%X{routing.label:-}
topK=%X{routing.topK:-}]`. Cloud profile uses `LogstashEncoder` which auto-includes
all MDC.

### D13.6 — Classifier smoke gated by profile, not by app entrypoint
The "throwaway smoke" suggested in Day-5 Step 2 was originally planted as a
`CommandLineRunner` on the `DevRagApplication` class, hitting Anthropic on every
startup including tests (401 with test-key). It is now `ClassifierSmokeRunner` in
`com.devrag.agent.internal`, gated by `@Profile("classifier-smoke")`. Opt in with
`--spring.profiles.active=...,classifier-smoke` to validate the
`@Qualifier("classifier")` ChatClient against a real key.

## Alternatives considered
- **Per-request `DocumentRetriever` reconstruction** — reject. Heavy, ties retriever
  lifecycle to request scope, defeats Spring AI's advisor model.
- **Request-scoped bean for routing state** — reject. Adds proxy machinery and a new
  scope contract; the advisor context already exists for exactly this.
- **`ThreadLocal<Integer>` for `topK`** — reject. Manual propagation, leaks across
  pooled threads, doesn't survive RAA's executor without bespoke work.
- **Bake routing into `RagService`** — reject. Couples routing to one entry point;
  the advisor pattern means any future `ChatClient` consumer in this codebase
  automatically benefits.
- **Constants left in `PreRetrievalClassificationAdvisor`** — reject. Modulith blocks the root-package
  references; `RoutingKeys` is the cleaner public surface.

## Consequences
- **MCP `answer_question` no longer "lies" about `topK`** — the parameter (1-50) is
  honored end-to-end via the explicit branch. Day-4 deferral closed.
- **REST `/api/query` `topK`** (`@Max(50)`) is honored the same way.
- **The router is a building block, not a feature gate.** Day-6 multi-hop will
  compose additional advisors on the same chain; nothing about Day-5 prevents that.
- The classifier is a *fast* Haiku call, but it is still a network round-trip per
  uncached request. If the latency tax becomes load-bearing, options: cache by
  normalized query, batch with the main call, or gate behind a length heuristic
  (deferred until measured).
