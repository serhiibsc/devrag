# ADR-004 — Memory Placement: REST stateful, MCP stateless

**Status:** Accepted

## Context

The system exposes two interfaces: a REST API and an MCP server. Both can engage in multi-turn conversations. Where should conversational memory live?

## Decision

- **REST endpoints:** stateful **per request, opt-in via the `X-Session-Id` header**. When the header is present, `MessageChatMemoryAdvisor` is applied to that call with the header value as `CONVERSATION_ID`; when absent, the request is stateless (no advisor). The server owns the conversation history, keyed by session id. (Original "always stateful" intent refined on Day 7 — see the closure block below.)
- **MCP tools:** stateless — pure functions of their arguments. No memory advisors on `@McpTool` methods.

Rationale: When Claude Desktop, Cursor, or Claude.ai calls a DevRAG MCP tool, the MCP **host** (the calling agent) already maintains the full conversation context. Adding server-side memory creates two competing conversation histories that will diverge — producing incorrect context synthesis and hard-to-debug failures.

## Consequences

- MCP tools must be designed as pure retrieval/synthesis functions — all required context must be passed as arguments.
- REST clients that want persistence must pass a consistent `sessionId` header.
- This is an architectural invariant enforced in code review — no `ChatMemory` beans may be injected into MCP tool classes.

## Day 7 closure (ADR-015 D7.7)

The memory placement above is now wired:

- **Store:** `InMemoryChatMemoryRepository` + `MessageWindowChatMemory`, window capped by `app.chat.memory.window` (default 20, `@Min(1) @Max(100)`). Both replace Spring AI's `ChatMemoryAutoConfiguration` defaults (`@ConditionalOnMissingBean`) so the cap is honoured.
- **Wiring:** a `MessageChatMemoryAdvisor` (order **-50**, between the classifier at -100 and RAA at 0) is applied **per call by `RagService`, only when an `X-Session-Id` is present** — not baked into any `ChatClient`. The advisor hard-requires a non-null `CONVERSATION_ID`, so a default-advisor approach fails every session-less request; gating on session presence makes memory opt-in. `RagService.answer(QueryRequest, ChatClient)` still lets the caller pick the client (REST → default, MCP → `mcpStateless`), closing invariant #16; MCP never supplies a session id, so it never gets memory.
- **Session key:** REST resolves the conversation id from the `X-Session-Id` header (not the JSON body); the React UI generates one per browser tab in `sessionStorage`. Absent header = stateless request.
- **No persistence (policy):** memory is process-local. Cloud Run scale-to-zero loses it **by design** — acceptable for a single-user demo. A durable `ChatMemoryRepository` (Redis/JDBC) is a drop-in replacement if persistence is ever needed.
