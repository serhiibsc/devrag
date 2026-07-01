# DevRAG MCP server — Claude Desktop setup

DevRAG exposes two MCP tools — `answer_question` (Markdown answer + citations) and
`search_docs` (raw JSON chunks) — over the **stdio** transport, which is what Claude Desktop
launches as a subprocess. (The same tools are also available over **Streamable HTTP** with the
`mcp-http` profile; see [Verifying over HTTP](#verifying-over-http-mcp-inspector).)

See [`claude-desktop-config.json`](./claude-desktop-config.json) for a ready-to-edit snippet.

## 1. Build the jar

```bash
./gradlew :backend:bootJar
```

Produces a single executable boot jar at:

```
backend/build/libs/backend.jar
```

Use the **absolute** path to this file in the config below (Claude Desktop does not expand `~`
or run from the repo directory).

## 2. Locate Claude Desktop's config file

| OS      | Path                                                                 |
|---------|----------------------------------------------------------------------|
| macOS   | `~/Library/Application Support/Claude/claude_desktop_config.json`    |
| Windows | `%APPDATA%\Claude\claude_desktop_config.json`                        |
| Linux   | `~/.config/Claude/claude_desktop_config.json`                        |

If the file does not exist yet, create it with the contents below. If it already has an
`mcpServers` object, add the `devrag` entry to it.

## 3. Wire the server

```json
{
  "mcpServers": {
    "devrag": {
      "command": "java",
      "args": [
        "-jar",
        "/absolute/path/to/devrag/backend/build/libs/backend.jar",
        "--spring.profiles.active=local,mcp-stdio"
      ],
      "env": {
        "ANTHROPIC_API_KEY": "sk-ant-...",
        "OPENAI_API_KEY": "sk-...",
        "QDRANT_URL": "http://localhost:6333"
      }
    }
  }
}
```

### Environment variables — what each profile actually needs

The snippet uses `local,mcp-stdio`. Under the **`local`** profile, embeddings come from Ollama
and the Qdrant host/port are hard-coded in `application-local.yml` (localhost:6334), so:

- **`ANTHROPIC_API_KEY` — required.** The chat model (`spring.ai.model.chat=anthropic`) calls it
  for every `answer_question`.
- **`OPENAI_API_KEY` — not used by `local`** (Ollama supplies embeddings). It *is* required if you
  switch to `localai,mcp-stdio` or `cloud,mcp-stdio`, which use OpenAI `text-embedding-3-small`.
- **`QDRANT_URL` — not read by `local`** (host is configured in YAML). It applies to the `cloud`
  profile (Qdrant Cloud); kept here so the snippet is copy-paste-ready when you switch profiles.

### Local infrastructure must be running first

`local,mcp-stdio` talks to local services. Before starting Claude Desktop:

```bash
docker compose up -d qdrant          # Qdrant on :6333 (HTTP) / :6334 (gRPC)
ollama serve                         # then: ollama pull bge-m3   (the `local` profile's embedding model)
```

If you don't want to run Ollama, use `--spring.profiles.active=localai,mcp-stdio` and set a real
`OPENAI_API_KEY` (OpenAI embeddings, still local Qdrant + Redpanda).

The corpus must already be ingested into Qdrant, otherwise both tools return empty results.

## 4. Verify

1. Fully **quit and restart** Claude Desktop (it spawns MCP subprocesses only at launch).
2. Ask Claude: **"list your tools"** → you should see `answer_question` and `search_docs`.
3. Ask Claude: **"use answer_question to ask about Quarkus reactive endpoints"** → expect a
   Markdown answer ending in a `**Sources:**` list.
4. Ask Claude: **"use search_docs for 'native image'"** → expect a JSON array of
   `{title, snippet, url, score, chunk_id}`.

Claude Desktop captures the server's **stderr** to a log file you can tail:

| OS    | MCP server log                                                        |
|-------|-----------------------------------------------------------------------|
| macOS | `~/Library/Logs/Claude/mcp-server-devrag.log`                         |
| Windows | `%APPDATA%\Claude\logs\mcp-server-devrag.log`                       |

Each tool call logs a line carrying its `correlationId` (from MCP `_meta.correlationId`, or a
generated UUID when the client omits it).

### Verifying over HTTP (MCP Inspector)

No Claude Desktop needed:

```bash
./gradlew :backend:bootRun --args='--spring.profiles.active=local,mcp-http'
npx @modelcontextprotocol/inspector            # point it at http://localhost:8080/mcp
```

The Streamable HTTP endpoint requires an `initialize` handshake (it returns an
`Mcp-Session-Id` header) before `tools/list` / `tools/call`.

## 5. Common failure modes

| Symptom | Cause | Fix |
|---------|-------|-----|
| Server won't start / `UnsupportedClassVersionError` | `java` on PATH is not JDK 25 | The jar is built for Java 25. Point `command` at a JDK 25 binary (e.g. an absolute path like `/Library/Java/.../bin/java`) or fix PATH. |
| Client shows "failed to parse" / protocol errors | **stdout pollution** — anything other than JSON-RPC on stdout corrupts the stream | `mcp-stdio` already sets `banner-mode=off`, `web-application-type=none`, and routes all logging to stderr (invariant #17). Never add `System.out.println`; check no dependency prints to stdout at startup. |
| Tools appear but every answer is "not covered" / empty | Corpus not ingested, or Qdrant not running | `docker compose up -d qdrant`, then run the ingestion pipeline. |
| `answer_question` errors, `search_docs` works | Missing/invalid `ANTHROPIC_API_KEY` (chat), or embedding backend down | Set a valid key; ensure Ollama (`local`) or OpenAI key (`localai`/`cloud`) is reachable. |
| `Connection refused :6334` at startup | Qdrant not up | Start Qdrant before launching Claude Desktop. |
| Port 8080 already in use | **HTTP mode only** — another process holds the port | Stop the conflicting process, or change `server.port`. (stdio mode binds no port.) |
