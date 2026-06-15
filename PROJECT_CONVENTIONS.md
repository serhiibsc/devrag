# DevRAG — Project Conventions

Coding, style, profile, and process conventions for the project, extracted from CLAUDE.md (the
canonical project-context pack). CLAUDE.md remains the source of truth; this file is a focused
reference for contributors. Section references point back to CLAUDE.md.

## Code & style

- **DTOs: Java records. Sum types: sealed interfaces.**
- **Lombok:** `compileOnly` + `annotationProcessor` only — never the Gradle Lombok plugin. Use it for
  boilerplate reduction on non-record classes. `@Slf4j` is the standard way to add a logger on all
  `@Component` / `@Service` / `@Configuration` classes — never declare `Logger` fields manually.
- **Package-private by default;** types crossing module boundaries live in the module's
  named-interface package.

### Lombok vs records (CLAUDE.md "Style")

- Prefer `record` for immutable data carriers (DTOs, events, simple value types).
- Lombok is allowed on Spring configuration classes and stateful services to reduce boilerplate.
- Do not use Lombok on data carriers where a Java record is a good fit.

### JavaDoc

- **No boilerplate JavaDoc** — never write "Constructor for X", getter/setter restatement, or
  param-name-restatement docs.
- JavaDoc **only** for non-obvious behavior, API contracts, invariants, or ADR-justified "why"
  rationale.

## Dependencies & versions (CLAUDE.md §2)

- **Default to the latest stable lib versions;** check before pinning, and flag drift in CLAUDE.md.

## Spring configuration (CLAUDE.md §2)

- **Config-property naming is kebab-case (dash-separated)** — Spring's relaxed-binding canonical
  form. E.g. `spring.ai.chat.memory.redis.time-to-live`, `ingest.chunk-size`,
  `app.cors.allowed-origin`, `index-name`, `key-prefix`, `initialize-schema`,
  `max-conversation-ids`, `max-messages-per-conversation`.
- **Jackson 3 under Boot 4.** Boot 4 / Spring 7 use Jackson 3 (`tools.jackson.*`); the auto-configured
  mapper bean is `tools.jackson.databind.json.JsonMapper`. Jackson 2 (`com.fasterxml.jackson.*`) is
  still on the classpath transitively but has **no** auto-configured `ObjectMapper` bean — inject
  `JsonMapper`, **not** `com.fasterxml...ObjectMapper` (the latter fails at startup with
  `NoSuchBean`). Jackson 3 serialization throws an **unchecked** `JacksonException` (no checked
  `JsonProcessingException`).
- **Disambiguate multiple Spring AI chat starters.** With more than one chat-model starter on the
  classpath, set `spring.ai.model.chat=<provider>` in `application.yml` (project default:
  `anthropic`) — otherwise startup fails with `NoUniqueBeanDefinitionException`. This bites the moment
  a second LLM starter is added **even if it is only used for embeddings** (e.g.
  `spring-ai-starter-model-openai` still pulls in the chat autoconfiguration).

## Profiles (CLAUDE.md §7)

- **Environment:** `local` (Ollama embed, stdio MCP, local Qdrant) / `cloud` (OpenAI embed, HTTP MCP,
  Qdrant Cloud).
- **Profile naming scheme:** `local` / `cloud` for environment; `produce` / `consume` for ingestion
  role; `ingest` for the local composite. `localai` = local Docker infra (Qdrant + Redpanda on
  localhost) + OpenAI embeddings (use when Ollama is unavailable). Profiles compose:
  `--spring.profiles.active=localai,ingest`.
- **MCP transport profiles:** `mcp-stdio` (no web server, stderr logging, Claude Desktop subprocess)
  and `mcp-http` (servlet, alongside REST). Mutually exclusive. Compose with `local` / `cloud`, e.g.
  `--spring.profiles.active=local,mcp-http`.
- **Diagnostic profiles:** `classifier-smoke` activates a one-shot `CommandLineRunner`
  (`ClassifierSmokeRunner`) that pings the `@Qualifier("classifier")` ChatClient at startup. Opt in
  for manual validation of the Haiku wiring; never active in tests or by default.

## Tests (CLAUDE.md §7)

- JUnit 5 + AssertJ. `@SpringBootTest` for smoke; `@ModuleTest` per module; TestContainers for the
  Qdrant integration test. Skip controller unit tests and coverage targets.

## Process & VCS (CLAUDE.md §7)

- **Conventional commits** (`feat:`, `fix:`, `docs:`, `chore:`, `refactor:`).
- Trunk-based on `main`, solo project, no PRs; each day = at least one logical commit.
- **Quarkus corpus tag:** plain `3.36.0` — no `.Final` suffix. GitHub tags never use `.Final`; do not
  append it.

## Daily verification playbook (CLAUDE.md §13)

Every day appends a `## Day N` section to `docs/dev-runbook.md` with the 6-part template:

1. **Preconditions** — what state the system must be in before starting.
2. **Smoke test** — fastest check that the day's feature is alive.
3. **Inspect the data** — curl/UI commands to confirm data is correct (vectors, offsets, response
   shape).
4. **IDE debug trail** — how to attach the debugger and what to break on.
5. **Edge cases** — at least one failure scenario and expected outcome.
6. **Comprehension prompts** — 2–3 test queries that exercise the day's feature end-to-end.

Day not complete until all 6 sections are written and personally walked through.
