# Streaming and Memory

_Consolidates ADR-004 (memory-placement) + ADR-015 (streaming-and-memory) + ADR-016 (durable-chat-memory)._

## ADR-004 — Memory Placement: REST stateful, MCP stateless

**Status:** Accepted

**Context.** The system exposes a REST API and an MCP server; both can engage in multi-turn conversations. Where should conversational memory live?

**Decision.**
- **REST endpoints:** stateful **per request, opt-in via the `X-Session-Id` header**. When present, `MessageChatMemoryAdvisor` is applied to that call with the header value as `CONVERSATION_ID`; when absent, the request is stateless (no advisor). The server owns the conversation history, keyed by session id. (Original "always stateful" intent refined Day 7 — see closure block.)
- **MCP tools:** stateless — pure functions of their arguments. No memory advisors on `@McpTool` methods.

Rationale: when Claude Desktop, Cursor, or Claude.ai calls a DevRAG MCP tool, the MCP **host** (the calling agent) already maintains the full conversation context. Server-side memory would create two competing histories that diverge — producing incorrect context synthesis and hard-to-debug failures.

**Consequences.**
- MCP tools must be pure retrieval/synthesis functions — all required context passed as arguments.
- REST clients that want persistence must pass a consistent `sessionId` header.
- Architectural invariant enforced in code review — no `ChatMemory` beans may be injected into MCP tool classes.

**Day 7 closure (ADR-015 D7.7).** The memory placement is now wired:
- **Store:** `InMemoryChatMemoryRepository` + `MessageWindowChatMemory`, window capped by `app.chat.memory.window` (default 20, `@Min(1) @Max(100)`). Both replace Spring AI's `ChatMemoryAutoConfiguration` defaults (`@ConditionalOnMissingBean`) so the cap is honoured.
- **Wiring:** a `MessageChatMemoryAdvisor` (order **-50**, between the classifier at -100 and RAA at 0) applied **per call by `RagService`, only when an `X-Session-Id` is present** — not baked into any `ChatClient`. The advisor hard-requires a non-null `CONVERSATION_ID`, so gating on session presence makes memory opt-in. `RagService.answer(QueryRequest, ChatClient)` lets the caller pick the client (REST → default, MCP → `mcpStateless`), closing invariant #16; MCP never supplies a session id, so it never gets memory.
- **Session key:** REST resolves the conversation id from the `X-Session-Id` header (not the JSON body); the React UI generates one per browser tab in `sessionStorage`. Absent header = stateless request.
- **No persistence (policy):** memory is process-local. Cloud Run scale-to-zero loses it **by design** — acceptable for a single-user demo. A durable `ChatMemoryRepository` (Redis/JDBC) is a drop-in replacement if needed. (Reversed for `cloud` by ADR-016.)

## ADR-015 — SSE streaming, REST memory, and the React chat UI (Day 7)

**Status:** Accepted (Day 7)

**Context.** Days 3–6 built a synchronous RAG pipeline (ADR-011), an MCP server (ADR-012), a query router (ADR-013), and multi-hop retrieval (ADR-014) — always one blocking `ChatClient.call()` returning one JSON `QueryResponse`. Day 7 adds the user-facing surface: token-by-token **streaming**, multi-turn **memory** on REST, and a **React chat UI** — without disturbing the sync path MCP depends on. Closes the Day-4 invariant-#16 deferral.

**Decision.**

### D7.1 — `Flux<ServerSentEvent<String>>` from a Servlet-stack MVC controller
The streaming endpoint returns a Reactor `Flux`, **not** an `SseEmitter`. Spring MVC carries reactive return types via `ReactiveAdapterRegistry`: `ReactiveTypeHandler` adapts the `Flux` to an `SseEmitter` (its `SseEmitterSubscriber`) and streams over Tomcat's async servlet support, blocking a servlet-async worker per emission. No WebFlux runtime — **invariant #6 (servlet stack only) holds**: `spring-webflux` is on the classpath only transitively (Spring AI's OpenAI client uses `WebClient`), but the running server is embedded Tomcat (`tomcat-embed-core` via `spring-boot-starter-web`), and the `Flux` is driven by `spring-webmvc`'s `ReactiveTypeHandler`.

**Async executor.** MVC's default async executor is an internal `SimpleAsyncTaskExecutor` ("not suitable for production under load"). `WebMvcAsyncConfig` overrides `configureAsyncSupport` to a virtual-thread `SimpleAsyncTaskExecutor` (`setVirtualThreads(true)`). A dedicated executor is used rather than Boot's `applicationTaskExecutor` because that bean backs off here — the app already defines a custom `Executor` (multi-hop fan-out, ADR-014 D6.5), tripping `TaskExecutionAutoConfiguration`'s `@ConditionalOnMissingBean(Executor.class)`. Virtual threads fit SSE: each stream holds its thread for the connection lifetime.

### D7.2 — Delimited streaming format on the streaming endpoint; structured output retained on sync
`BeanOutputConverter`'s JSON envelope is incompatible with token-streaming UX (streaming raw output would emit `{"answer":"…` as "tokens"). The streaming path uses a **delimited format** preserving ADR-009's index-only citation contract while producing clean prose deltas.
- A separate prompt `prompts/rag-system-streaming.md` — sync instructions minus the JSON directive — asks the model to write prose, then emit exactly one trailing line `CITED: [n, n, n]` of the 1-based indices used. No JSON envelope.
- `RagService.streamAnswer` calls `.stream()` (not `.call()`), with **no** `BeanOutputConverter`. Deltas are emitted as `token` SSE events until the running buffer first contains `\nCITED:`; from then deltas are collected but not emitted, so the citation line never leaks.
- On completion the indices are parsed (`\nCITED:\s*\[(.*?)\]`), hydrated via the existing `CitationHydrator`, and emitted as one `citations` event. A missing/malformed line degrades to empty citations + a `warning` event (`citation-line-missing`); an empty `CITED: []` is valid (emits empty citations, no warning). LLM failure emits an `error` event, then the Flux completes.
- **The sync path (`POST /api/query`, `RagService.answer`) is unchanged** — still `BeanOutputConverter<LlmRagAnswer>` + the original prompt, preserving the ADR-009/ADR-011 contract for MCP.

Implementation note: the stream reads `.stream().chatClientResponse()` (not bare `.content()`), because citation hydration needs the retrieved documents, and RAA attaches them (`DOCUMENT_CONTEXT`) only to the finish-reason response (`BaseAdvisor.adviseStream`).

### D7.3 — POST + JSON body + `X-Session-Id` header, consumed by `fetch` + `ReadableStream`
The browser sends `POST /api/query/stream` with a JSON body and an `X-Session-Id` header, parsing SSE frames from `fetch().body.getReader()`. Native `EventSource` is rejected: GET-only, cannot send a body or custom headers (no session header, no JSON query), and strips one leading space after `data:` — which would corrupt whitespace-significant prose deltas (Spring's `SseEmitter` writes `data:` with no padding space, so the parser slices exactly past the field name and never trims).

### D7.4 — `RagService.answer(QueryRequest, ChatClient)`: the caller selects the client
`answer` takes the `ChatClient` as a parameter. REST passes the default `@Primary` bean; MCP tools pass `@Qualifier("mcpStateless")`. (Memory is applied per call, gated on session id — D7.7 — so neither client is structurally "memory-bearing".) Closes the Day-4 deferral and **promotes invariant #16 to its positive form** (MCP tools MUST pass `mcpStateless`), guarded by `McpToolArchitectureTest` (ArchUnit).

### D7.5 — New endpoint `POST /api/query/stream`; `POST /api/query` stays synchronous
A dedicated streaming endpoint, rather than content negotiation on one endpoint. The sync endpoint still serves MCP `answer_question` and any non-streaming consumer. Both delegate to the shared `promptSpec` advisor wiring (classification → memory → RAA); only `.call()` vs `.stream()` differs.

### D7.6 — Frontend: Vite + React + TypeScript + Tailwind v4
`frontend/` scaffolded with Vite 8 / React 19 / TS. Tailwind **v4** via `@tailwindcss/vite` (no `tailwind.config.js`/PostCSS; `@import "tailwindcss";` in `index.css`). State via `useState`; SSE consumed via `fetch` + `ReadableStream` (D7.3). Session id generated once per tab with `crypto.randomUUID()`, stored in `sessionStorage` under `devrag.sessionId`.

### D7.7 — `InMemoryChatMemoryRepository` + `MessageWindowChatMemory(maxMessages=window)`
`MessageChatMemoryAdvisor` is applied **per call by `RagService`, only when a non-blank `X-Session-Id` is present** — *not* a default advisor on any `ChatClient`. The advisor hard-requires a non-null `CONVERSATION_ID` (`BaseChatMemoryAdvisor.getConversationId` asserts it), so baking it into the default client would make every session-less request fail with `conversationId cannot be null`, and a generated id would leak conversations into the store unboundedly. Gating on session presence makes memory strictly opt-in; MCP never supplies a session id, so it is always stateless (ADR-004). `app.chat.memory.window` (default 20, `@Min(1) @Max(100)`) caps the window. Advisor order is **-50** — after the classifier (-100, resolves `topK`) and before RAA (0): conversation history should expand the query before retrieval, but routing doesn't depend on memory. **No persistence** — Cloud Run scale-to-zero loses memory by design (acceptable for a demo); see ADR-004 Day-7 amendment.

### D7.8 — CORS via `app.cors.allowed-origin`, scoped to `/api/**`
`CorsConfig` (`WebMvcConfigurer`) maps `/api/**` only — `/mcp` excluded (server-to-server, no browser). Single env-driven origin (`CORS_ALLOWED_ORIGIN`, local default `http://localhost:5173`); methods `GET/POST/OPTIONS`; allowed headers `Content-Type`, `X-Session-Id`, `X-Correlation-Id`; exposes `X-Correlation-Id`; `allowCredentials(false)`.

**Cross-references.** ADR-004 (memory placement, wired here + Day-7 no-persistence amendment); ADR-006 (`CORS_ALLOWED_ORIGIN` injected per environment by the deploy workflow); ADR-009 (citation hydration, preserved on both paths — sync via `BeanOutputConverter`, stream via the `CITED:` index line, both index-only + server-hydrated); ADR-011 (sync pipeline unchanged); ADR-012 (MCP stays synchronous; `mcpStateless` pass-through); ADR-013 / ADR-014 (advisor seam + `ContextRegistry` MDC propagation; `session.id` and `streaming` join the same seam).

**Consequences.**
- **Sync path is regression-guarded.** MCP and `POST /api/query` keep `BeanOutputConverter` and the original prompt.
- **Citations survive streaming.** The `CITED:` delimiter keeps ADR-009 intact; the trade is one prompt-discipline dependency covered by the `citation-line-missing` degradation path.
- **Memory is process-local, ephemeral, opt-in.** Applied only with `X-Session-Id`; restart or scale-to-zero clears it (later durable via ADR-016).
- **Session-less requests stay stateless.** A REST call without `X-Session-Id` runs with no memory advisor — no `conversationId cannot be null`, no store growth. (`QueryControllerSmokeTest` posts without the header.)
- **Observability.** New MDC keys `session.id` + `streaming` ride the Reactor seam; dev log bracket `sess=… stream=…`; cloud `LogstashEncoder` picks them up.
- **Deferred:** clickable inline `[n]` markers; durable memory; per-stream latency metrics (Day 8).

## ADR-016 — Durable chat memory (Redis) + tracking/admin surface (Day 8)

**Status:** Accepted (Day 8)

**Context.** ADR-004 / ADR-015 D7.7 wired memory with `InMemoryChatMemoryRepository` + `MessageWindowChatMemory` — process-local and ephemeral, so a conversation evaporates on every cold start. Day 8 makes the **cloud** profile's memory durable while keeping local dev dependency-free, and adds a scoped operator surface to inspect/delete stored conversations. Memory placement (REST opt-in via `X-Session-Id`, MCP always stateless), the window cap, and the per-call advisor wiring (order `-50`) all carry over unchanged — only the repository implementation and admin surface are added.

**Decision.**

### D8.1 — Dual eviction: count cap + time cap, both apply
`MessageWindowChatMemory(maxMessages = app.chat.memory.window)` keeps the **count cap** (default 20, `@Min(1) @Max(100)`). Redis adds a **time cap** via `spring.ai.chat.memory.repository.redis.time-to-live`. The two apply independently: the window bounds how much history feeds the LLM per call (relevance / token budget); the TTL bounds how long an idle conversation survives (storage hygiene / privacy). Conflating them would force one number to mean both.

### D8.2 — Redis only in `cloud`; `local` stays in-memory
The `ChatMemoryRepository` bean is **profile-gated**. `cloud` binds `RedisChatMemoryRepository`; `local` keeps `InMemoryChatMemoryRepository`. Everything else — `MessageWindowChatMemory`, the per-call `MessageChatMemoryAdvisor` (order `-50`, opt-in on a non-blank `X-Session-Id`, never a default advisor) — is unchanged, depending only on the `ChatMemoryRepository` interface. The implementation swaps behind the seam; the inner loop needs no Redis container.

### D8.3 — Artifact + configuration (version flagged)
`spring-ai-starter-model-chat-memory-repository-redis` provides the auto-configured `RedisChatMemoryRepository`, bound from `spring.ai.chat.memory.repository.redis.*` (connection + `time-to-live`). Version is **BOM-managed** by `spring-ai-bom`; the project pins `spring-ai = 2.0.0-M8` (`gradle/libs.versions.toml`).

**GA resolution (verified at 2.0.0 GA — supersedes the flag).** Two corrections, confirmed by decompiling the GA autoconfigure sources:
- **Property prefix is `spring.ai.chat.memory.redis.*`, NOT `…repository.redis.*`.** The `repository` token is in the *artifact id*, not the config prefix (verified against `RedisChatMemoryProperties.java:34`). TTL key = `spring.ai.chat.memory.redis.time-to-live` (a `Duration`); other keys: `host` / `port` / `index-name` / `key-prefix` / `initialize-schema` / `max-conversation-ids` / `max-messages-per-conversation`.
- **Connection caveat — Memorystore must be provisioned with no AUTH and no in-transit TLS.** The autoconfig builds `new JedisPooled(host, port)` from the AI prefix only — no password / username / TLS property. If AUTH/TLS is ever required, supply a custom `@ConditionalOnMissingBean JedisPooled` bean (the autoconfig's `JedisPooled` is `@ConditionalOnMissingBean`, so it yields). Consequence for tests: `@ServiceConnection` does **not** wire this repo (it feeds `spring.data.redis.*`, which the autoconfig ignores) — the D8.5 test injects host/port via the AI prefix against a `redis/redis-stack-server` image (needed for the RediSearch `FT.*` index).

### D8.4 — Tracking / admin surface over the repository
A small read/delete operator surface over the `ChatMemoryRepository`: **list** conversation ids (`findConversationIds()`), **view** one conversation's messages (`findByConversationId`), **delete** a conversation (`deleteByConversationId`). Exposed as admin REST endpoints plus a small React panel. This **deliberately pierces** ADR-004's "memory is opaque per-session" — that invariant constrains the *conversational* path (one session cannot read another's history through the chat API). The admin surface is an explicit, out-of-band **operator** view: scoped, acknowledged, not part of the chat contract.

### D8.5 — TestContainers-Redis test for the repository
The repository contract is verified against a real Redis via TestContainers: round-trip `add → findByConversationId`, window + TTL eviction, and `deleteByConversationId`. Cloud Redis **provisioning** is Day 11 (ADR-006 Day 7→8 amendment); Day 8 proves the repo against a container.

**Alternatives considered (kept).**
- **JDBC / Postgres `ChatMemoryRepository`** — reject for now. Redis fits TTL-evicting ephemeral memory natively (no schema migration, native expiry). Revisit only if memory needs relational querying / joins.
- **Single eviction (window-only or TTL-only)** — reject. Window-only never frees idle storage; TTL-only never bounds per-call token cost. Dual eviction (D8.1) covers both.
- **Redis on `local` too** — reject. Adds a mandatory container to the inner loop for no demo benefit.
- **No admin surface** — reject. A scoped operator view is worth the acknowledged tension with ADR-004.

**Cross-references.** ADR-004 (memory placement; MCP stays stateless — it never supplies a session id, so durability changes nothing for MCP); ADR-006 (deployment topology; the "scale-to-zero loses memory by design" policy is reversed for `cloud`); ADR-015 (D7.7 wiring, unchanged except the repository bean swaps by profile).

**Consequences.**
- **Cloud conversations survive scale-to-zero and restarts** (until TTL expires) — reverses ADR-015's "ephemeral by design" for `cloud` only.
- **Local dev is unchanged** — no Redis dependency.
- **New infra + networking** deferred to Day 11 and cost-controlled (provision for the demo recording, delete after).
- **The admin surface is a privacy-relevant capability** — can read/delete any stored conversation. Acceptable for a single-user tool; would need authorization before multi-user exposure.
- **GA-bump risk is bounded but real** — the artifact/property drift watch (D8.3) is the one thing to re-verify at Spring AI 2.0 GA.

### Post-acceptance finding (pre-Day-11)
Two issues surfaced while verifying the cloud path; both resolved.
- **GCP Memorystore cannot host `RedisChatMemoryRepository`.** The repo stores messages as RedisJSON and queries with RediSearch; Memorystore's `FT.CREATE` supports **`ON HASH` + `VECTOR` only** — no JSON indexing. So the original D8.2/D8.3 plan (Memorystore Basic) would have failed at index/query time. **Cloud Redis = Redis Cloud free tier**, which ships RedisJSON + RediSearch at no cost. Supersedes ADR-006's "Managed Redis: Memorystore" bullet.
- **The repo never activated via auto-config — on cloud either.** `RedisChatMemoryAutoConfiguration` declares its bean `@ConditionalOnMissingBean(ChatMemory, ChatMemoryRepository, …)`. Our `ChatMemory` bean (D7.7) always exists, so the autoconfig **silently backed off** and the framework default `InMemoryChatMemoryRepository` won — durable memory had never actually run. **Fix:** the autoconfig stays excluded; on `cloud` we **construct `RedisChatMemoryRepository` explicitly** (`ChatMemoryConfiguration`) from the `spring.data.redis.*` connection (same source as the actuator Redis health indicator). The interface-seam `ChatMemory` and the advisor wiring (order `-50`, D7.7) are unchanged.
- **TTL preserved.** The D8.1 time cap survives manual construction — `RedisChatMemoryRepository`'s builder exposes `timeToLive(Duration)`, wired from `app.chat.memory.ttl` (default 24h).
- **Networking: no VPC connector.** Redis Cloud is reached over its public `rediss://` endpoint (TLS + auth), injected as `REDIS_URL` (→ `spring.data.redis.url`) via Secret Manager. The Serverless VPC Access connector (ADR-006 Day 7→8) is dropped.
- **Verified (cloud profile against a local `redis-stack` container):** context starts; `RedisChatMemoryAutoConfiguration` is in *Exclusions*; a two-turn `/api/query/stream` round-trip on one `X-Session-Id` persisted to Redis (`FT._LIST` → `chat-memory-idx`; `chat-memory:<id>:*` message keys) and the follow-up recalled the first turn.

**Day-11 gate (TLS residual).** The full chain was verified against local plaintext redis-stack; the `rediss://` TLS + auth handshake is the one path never exercised. Both clients reading `spring.data.redis.url` (Jedis chat-memory `RedisClient` and Boot's Lettuce health-indicator factory) are validated by a single cloud-profile boot against the live endpoint. Before any Cloud Run deploy: (1) provision Redis Cloud free tier; (2) set `REDIS_URL`'s scheme to match the DB's TLS setting (`rediss://` if enabled, `redis://` + auth if not); (3) boot the `cloud` profile locally against it and confirm no `SSLHandshakeException` (Redis Cloud presents a public-CA cert; default JVM truststore should validate — if not, that's a `JedisClientConfig` trust-store change, not a redesign).
