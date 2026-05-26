# ADR-005 — MCP SDK: Spring AI starters as primary, bare java-sdk for one tool

**Status:** Accepted

## Context

Need to expose MCP tools over two transports: stdio (Claude Desktop) and Streamable HTTP (Claude.ai, Cursor). Two SDK options exist: the Spring AI MCP starters (higher-level) and the bare `modelcontextprotocol/java-sdk` (lower-level).

## Decision

**Primary:** `spring-ai-starter-mcp-server` (stdio) and `spring-ai-starter-mcp-server-webmvc` (Streamable HTTP), activated via Spring profile.

**Depth demonstration:** One tool (`search_docs`) is additionally wired via the bare `io.modelcontextprotocol.sdk:mcp` using `McpServer.sync(...).tool(...)`. This exposes what the Spring AI starter abstracts:
- `McpServer` lifecycle (start/stop)
- `Tool` schema registration (JSON Schema manually written)
- `ToolHandler` implementation (raw `McpSchema.CallToolResult`)
- Transport binding (`StdioServerTransport` / `HttpServerTransport`)

DESIGN.md section 4 documents the abstraction layers side-by-side.

## Consequences

- The bare SDK tool and the Spring AI starter tools must not conflict — ensured by registering the bare tool on a separate `McpServer` instance (not managed by Spring AI autoconfiguration).
- The Spring AI starter abstracts away schema generation, Spring bean discovery, and transport lifecycle — the bare tool demonstrates this cost explicitly.
- Profile-based activation (`local` → stdio, `cloud` → HTTP) means the same tool code works across transports.
