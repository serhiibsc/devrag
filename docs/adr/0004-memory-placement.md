# ADR-004 — Memory Placement: REST stateful, MCP stateless

**Status:** Accepted

## Context

The system exposes two interfaces: a REST API and an MCP server. Both can engage in multi-turn conversations. Where should conversational memory live?

## Decision

- **REST endpoints:** stateful via `MessageChatMemoryAdvisor`. The server owns the conversation history, keyed by session ID in the request.
- **MCP tools:** stateless — pure functions of their arguments. No memory advisors on `@McpTool` methods.

Rationale: When Claude Desktop, Cursor, or Claude.ai calls a DevRAG MCP tool, the MCP **host** (the calling agent) already maintains the full conversation context. Adding server-side memory creates two competing conversation histories that will diverge — producing incorrect context synthesis and hard-to-debug failures.

## Consequences

- MCP tools must be designed as pure retrieval/synthesis functions — all required context must be passed as arguments.
- REST clients that want persistence must pass a consistent `sessionId` header.
- This is an architectural invariant enforced in code review — no `ChatMemory` beans may be injected into MCP tool classes.
