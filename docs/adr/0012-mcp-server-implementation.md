# ADR-012 — MCP server implementation

## Status
Accepted (Day 4).

## Context
ADR-005 locks the SDK choice (Spring AI starter + bare java-sdk for depth).
This ADR locks the *how*: transport packaging, statelessness enforcement,
bare-SDK registration scope, tool return shapes, and MDC propagation.

## Decision

### D12.1 — Transport packaging: two profiles
`mcp-stdio` and `mcp-http` are mutually-exclusive Spring profiles. The image
ships with both starters on the classpath; the active profile selects which
transport is bootstrapped. Composes with `local` / `cloud`.

Consequence: stdio profile sets `spring.main.web-application-type=none` and
`spring.main.banner-mode=off`. HTTP profile runs the MCP endpoint alongside REST.

### D12.2 — Stateless `ChatClient` for MCP tools
A second `ChatClient` bean qualified `@Qualifier("mcpStateless")` has no
`MessageChatMemoryAdvisor`. MCP tool methods inject this qualifier. Existing
REST-path `ChatClient` keeps memory.

Consequence: invariant #7 ("no conversational state in MCP transport") is
enforced by qualifier selection at injection sites, not by remembering to
omit an advisor at call sites.

Verified Day 4: Spring AI M7 surfaces request `_meta` to `@McpTool` methods
via an `org.springframework.ai.mcp.annotation.McpMeta` parameter
(`AbstractMcpToolMethodCallback` injects `new McpMeta(callToolRequest.meta())`).
Both registration paths (starter `@McpTool` and bare-SDK handler) read
`_meta.correlationId` natively; UUID generation is fallback only when the
client omits the field. No asymmetry between paths.

**Day-7 closure (ADR-015 D7.4).** When REST memory landed on Day 7,
`RagService.answer` was refactored to take the `ChatClient` as a parameter
rather than holding its own. The caller now selects the client: the REST path
passes the default `@Primary` bean; MCP tools pass `@Qualifier("mcpStateless")`.
Memory is applied per call by `RagService`, gated on an `X-Session-Id` (ADR-015
D7.7), and MCP never supplies one — so the "REST keeps memory / MCP stays
stateless" split is enforced both by the qualifier at the injection site and by
the session gate at the call site. Invariant #16 is promoted to its positive form and guarded by
`McpToolArchitectureTest` (ArchUnit fails the build if a default `ChatClient`
is injected anywhere under `com.devrag.api.mcp`).

### D12.3 — Bare-SDK tool registered on the starter's server bean
`search_docs` is built via `io.modelcontextprotocol:mcp` APIs and registered
on the auto-configured `McpSyncServer` bean (one server, mixed registration
styles). `answer_question` uses the starter's `@McpTool` discovery path.

Consequence: side-by-side comparison demonstrates exactly what the starter
abstracts (annotation scanning, schema generation, deserialization, lifecycle).
No second transport, no second port. Documented in DESIGN.md §4.

### D12.4 — Asymmetric tool return shapes
- `answer_question` → Markdown string (answer body + inline `[1][2]` refs +
  "Sources:" footer with title + URL). Consumer is Claude Desktop / human.
- `search_docs` → JSON array of `{title, snippet, url, score, chunk_id}`.
  Consumer is the Day 6 multi-hop agent loop, which parses results
  programmatically.

Consequence: optimize each tool for its actual consumer. Consistency between
the two is not a design goal.

### D12.5 — MDC correlation ID for MCP tools
Each MCP tool reads `_meta.correlationId` from the request if present; falls
back to `UUID.randomUUID()`. Pushed to MDC via `Mdc.CORRELATION_ID` in
try/finally.

Verified Day 4 (see D12.2): M7 surfaces `_meta` natively to both paths, so
`answer_question` and `search_docs` read `_meta.correlationId` directly — no
asymmetry, no UUID-only fallback path. The shared `McpCorrelation` helper applies
the read-or-generate + MDC try/finally identically for both tools.

## Alternatives considered
See Day 4 thread (D1, D2, D4, D5, D6, D7 options).