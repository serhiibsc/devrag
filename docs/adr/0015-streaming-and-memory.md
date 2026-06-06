# ADR-015 — SSE streaming, REST memory, and the React chat UI (Day 7)

**Status:** Accepted
**Date:** Day 7

## Context
Days 3–6 built a synchronous RAG pipeline (ADR-011), an MCP server (ADR-012), a query
router (ADR-013), and multi-hop retrieval (ADR-014). The answer was always computed with a
single blocking `ChatClient.call()` and returned as one JSON `QueryResponse`. Day 7 adds the
user-facing surface: token-by-token **streaming**, multi-turn **conversation memory** on the
REST path, and a **React chat UI** — without disturbing the sync path that MCP and other
callers depend on.

ADR-004 located memory (REST stateful, MCP stateless) but deferred the wiring. ADR-009 locked
citations to server-side hydration from LLM-supplied indices. ADR-011/013/014 lock the sync
pipeline and the advisor seam. This ADR composes on all of them and closes the Day-4
invariant-#16 deferral.

## Decision

### D7.1 — `Flux<ServerSentEvent<String>>` returned from a Servlet-stack MVC controller
The streaming endpoint returns a Reactor `Flux`, **not** an `SseEmitter`. Spring MVC carries
reactive return types via `ReactiveAdapterRegistry`: `ReactiveTypeHandler` adapts the `Flux`
to an `SseEmitter` internally (its `SseEmitterSubscriber`) and streams over Tomcat's async
servlet support. No WebFlux runtime is involved — **invariant #6 (servlet stack only) holds**.

This is the interview-substrate moment: *returning a reactive type from `@RestController` on
the Servlet stack does not make the app reactive.* The `spring-webflux` jar is on the
classpath transitively (Spring AI's OpenAI client uses `WebClient`), but the running server is
embedded Tomcat (`tomcat-embed-core` via `spring-boot-starter-web`); the `Flux` is driven by
`spring-webmvc`'s `ReactiveTypeHandler`, which blocks a servlet-async worker per emission.

**Async executor (production-readiness).** MVC's default async executor is an internal
`SimpleAsyncTaskExecutor` that warns it is "not suitable for production under load" (a new
thread per request, unbounded, unmanaged). `WebMvcAsyncConfig` overrides
`configureAsyncSupport` to a virtual-thread `SimpleAsyncTaskExecutor` (`setVirtualThreads(true)`).
A dedicated executor is used rather than Boot's `applicationTaskExecutor` because that bean
backs off here — the app already defines a custom `Executor` (multi-hop fan-out, ADR-014 D6.5),
tripping `TaskExecutionAutoConfiguration`'s `@ConditionalOnMissingBean(Executor.class)`.
Virtual threads fit SSE: each stream holds its thread for the connection lifetime; unbounded
virtual threads make that cheap.

### D7.2 — Delimited streaming format on the streaming endpoint; structured output retained on sync
`BeanOutputConverter`'s JSON envelope is incompatible with token-streaming UX: streaming the
raw model output would emit JSON fragments (`{"answer":"…`) as "tokens". The streaming path
therefore uses a **delimited format** that preserves ADR-009's index-only citation contract
while producing clean prose deltas.

- A separate prompt `prompts/rag-system-streaming.md` — the sync instructions minus the JSON
  directive — asks the model to write prose, then emit exactly one trailing line
  `CITED: [n, n, n]` of the 1-based indices it used. No JSON envelope.
- `RagService.streamAnswer` calls `.stream()` (not `.call()`), with **no** `BeanOutputConverter`.
  Deltas are emitted as `token` SSE events until the running buffer first contains `\nCITED:`;
  from then on deltas are collected but not emitted, so the citation line never leaks to the UI.
- On completion the indices are parsed from the buffer (`\nCITED:\s*\[(.*?)\]`), hydrated via
  the existing `CitationHydrator`, and emitted as one `citations` event. A missing or malformed
  line degrades to empty citations + a `warning` event (`citation-line-missing`); an empty
  `CITED: []` is valid (no sources used) and emits empty citations with no warning. LLM failure
  emits an `error` event, then the Flux completes.
- **The sync path (`POST /api/query`, `RagService.answer`) is unchanged** — still
  `BeanOutputConverter<LlmRagAnswer>` + the original prompt, preserving the ADR-009/ADR-011
  contract for MCP and other sync consumers.

Implementation note: the stream reads `.stream().chatClientResponse()` (not bare `.content()`),
because citation hydration needs the retrieved documents, and RAA attaches them
(`DOCUMENT_CONTEXT`) only to the finish-reason response (`BaseAdvisor.adviseStream`). Mapping
each response to its content delta yields the same clean prose tokens *and* exposes the
documents.

### D7.3 — POST + JSON body + `X-Session-Id` header, consumed by `fetch` + `ReadableStream`
The browser sends `POST /api/query/stream` with a JSON body and an `X-Session-Id` header, and
parses SSE frames from `fetch().body.getReader()`. Native `EventSource` is rejected: it is
GET-only, cannot send a request body or custom headers (so no session header, no JSON query),
and strips one leading space after `data:` — which would corrupt whitespace-significant prose
deltas (Spring's `SseEmitter` writes `data:` with no padding space, so the parser slices
exactly past the field name and never trims).

### D7.4 — `RagService.answer(QueryRequest, ChatClient)`: the caller selects the client
`answer` takes the `ChatClient` as a parameter. The REST path passes the default `@Primary`
bean; MCP tools pass `@Qualifier("mcpStateless")`. (Memory is applied per call, gated on session
id — see D7.7 — so neither client is structurally "memory-bearing".) This closes the Day-4
deferral and **promotes invariant #16 to its positive form** (MCP tools MUST pass
`mcpStateless`), guarded by `McpToolArchitectureTest` (ArchUnit).

### D7.5 — New endpoint `POST /api/query/stream`; `POST /api/query` stays synchronous
A dedicated streaming endpoint, rather than content negotiation on one endpoint. The sync
endpoint is unchanged and still serves MCP `answer_question` and any non-streaming consumer.
Both delegate to the shared `promptSpec` advisor wiring (classification → memory → RAA); only
`.call()` vs `.stream()` differs.

### D7.6 — Frontend: Vite + React + TypeScript + Tailwind v4
`frontend/` scaffolded with Vite 8 / React 19 / TS. Tailwind **v4** via `@tailwindcss/vite`
(no `tailwind.config.js`/PostCSS; `@import "tailwindcss";` in `index.css`). State via
`useState`; SSE consumed via `fetch` + `ReadableStream` (D7.3). Session id is generated once
per tab with `crypto.randomUUID()` and stored in `sessionStorage` under `devrag.sessionId`
("tab = conversation" is the right lifetime for D7.7 memory).

### D7.7 — `InMemoryChatMemoryRepository` + `MessageWindowChatMemory(maxMessages=window)`
`MessageChatMemoryAdvisor` is applied **per call by `RagService`, only when a non-blank
`X-Session-Id` is present** — it is *not* a default advisor on any `ChatClient`. The advisor
hard-requires a non-null `CONVERSATION_ID` (`BaseChatMemoryAdvisor.getConversationId` asserts
it), so baking it into the default client would make every session-less request fail with
`conversationId cannot be null`, and falling back to a generated id would leak conversations
into the in-memory store unboundedly. Gating on session presence makes memory strictly opt-in;
MCP never supplies a session id, so it is always stateless (ADR-004). This is also consistent
with how `RagService` already composes classification + RAA per call rather than baking them
into the client. `app.chat.memory.window` (default 20, `@Min(1) @Max(100)`) caps the window.
Advisor order is **-50** — after the classifier (-100, resolves `topK`) and before RAA (0):
conversation history should expand the query before retrieval, but routing doesn't depend on
memory. **No persistence** — Cloud Run scale-to-zero loses memory by design (acceptable for a
demo); see the ADR-004 Day-7 amendment.

### D7.8 — CORS via `app.cors.allowed-origin`, scoped to `/api/**`
`CorsConfig` (`WebMvcConfigurer`) maps `/api/**` only — `/mcp` is excluded (server-to-server,
no browser). Single env-driven origin (`CORS_ALLOWED_ORIGIN`, local default
`http://localhost:5173`); methods `GET/POST/OPTIONS`; allowed headers `Content-Type`,
`X-Session-Id`, `X-Correlation-Id`; exposes `X-Correlation-Id`; `allowCredentials(false)`.

## Alternatives considered
- **(D7.1 a) `SseEmitter` return** — reject. Workable, but manual lifecycle (subscribe,
  complete, error, timeout) for what `ChatClient.stream()` already gives as a `Flux`. The
  `Flux` return is less code and the same servlet-stack mechanism underneath.
- **(D7.2 a) Two-phase SSE with structured output** — reject (superseded). Streaming the raw
  `BeanOutputConverter` JSON and parsing the accumulated text for citations would stream the
  JSON envelope as visible "tokens". The delimited format (c.2) keeps prose clean while still
  letting the LLM choose citations by index.
- **(D7.3 a') `EventSource` + query-string session** — reject. GET-only, no body, no headers;
  the session id would ride the URL and the query couldn't be a JSON body. Plus the
  leading-space stripping corrupts prose deltas.
- **(D7.5 b) Single endpoint with content negotiation** — reject. Overloading `/api/query` on
  `Accept: text/event-stream` couples two very different return shapes (`QueryResponse` vs
  `Flux<ServerSentEvent>`) and complicates the MCP-facing contract. Two endpoints are clearer.

## Cross-references
- **ADR-004** — memory placement; this ADR wires it and adds the Day-7 no-persistence amendment.
- **ADR-006** — deployment topology; `CORS_ALLOWED_ORIGIN` is injected per environment by the
  deploy workflow (no default in `cloud`).
- **ADR-009** — citation hydration; preserved on both paths (sync via `BeanOutputConverter`,
  stream via the `CITED:` index line — both index-only, server-hydrated).
- **ADR-011** — sync RAG pipeline; unchanged.
- **ADR-012** — MCP stays synchronous; D12.2 closure documents the `mcpStateless` pass-through.
- **ADR-013 / ADR-014** — advisor seam + `ContextRegistry` MDC propagation; `session.id` and
  `streaming` join the same seam so they resolve on the SSE Flux threads.

## Consequences
- **Sync path is regression-guarded.** MCP and `POST /api/query` keep `BeanOutputConverter` and
  the original prompt; the runbook smoke #1 asserts the Day-6 response shape is unchanged.
- **Citations survive streaming.** The `CITED:` delimiter keeps ADR-009 intact while giving
  clean prose tokens; the trade is one prompt-discipline dependency (the model must emit the
  line) covered by the `citation-line-missing` degradation path.
- **Memory is process-local, ephemeral, and opt-in.** Applied only when `X-Session-Id` is
  present; restart or scale-to-zero clears it. Fine for a single-user demo; a durable
  `ChatMemoryRepository` (Redis/JDBC) is a drop-in later.
- **Session-less requests stay stateless.** A REST call without `X-Session-Id` (e.g. a raw
  `curl`, the Day-6 smoke) runs with no memory advisor — no `conversationId cannot be null`,
  no store growth. (Regression: `QueryControllerSmokeTest` posts without the header.)
- **Observability.** New MDC keys `session.id` + `streaming` ride the Reactor seam and appear
  in the dev log bracket (`sess=… stream=…`); the cloud `LogstashEncoder` picks them up
  automatically.
- **Deferred:** clickable inline `[n]` citation markers (Step-6 footer only for now); durable
  memory; per-stream latency metrics (Day 8).
