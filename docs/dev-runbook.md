# Dev Runbook — Ingestion Pipeline

## Cleanup / Reset

```bash
# Delete Qdrant collection only (keeps Kafka topics/offsets intact)
curl -X DELETE http://localhost:6333/collections/devrag_oai_1536

# Reset Kafka topic offsets (wipe all messages in the topics)
docker exec devrag-redpanda-1 rpk topic delete quarkus.docs.chunks quarkus.docs.chunks.dlt
docker exec devrag-redpanda-1 rpk topic create quarkus.docs.chunks --brokers redpanda:9092 --replicas 1 --partitions 1
docker exec devrag-redpanda-1 rpk topic create quarkus.docs.chunks.dlt --brokers redpanda:9092 --replicas 1 --partitions 1

# Full reset — wipe ALL Docker volumes (Qdrant + Redpanda + Ollama data)
docker compose down -v && docker compose up -d
```

## Check state

```bash
# Qdrant: how many vectors are stored
curl -s 'http://localhost:6333/collections/devrag_oai_1536' | python3 -m json.tool | grep points_count

# Kafka: topic offsets
docker exec devrag-redpanda-1 rpk topic describe quarkus.docs.chunks
docker exec devrag-redpanda-1 rpk topic describe quarkus.docs.chunks.dlt

# Qdrant UI
open http://localhost:6333/dashboard

# Redpanda Console UI
open http://localhost:8085

# Spring Boot health
curl http://localhost:8080/actuator/health
```

---

## Debug JVM (remote attach)

```bash
# Suspend on port 5005 — JVM waits for debugger before starting
./gradlew :backend:bootRun --debug-jvm

# Start without suspending (useful to attach after boot)
./gradlew :backend:bootRun --debug-jvm=false
```

IntelliJ: **Run → Attach to Process → localhost:5005**

---

## (b) Sync ingest → ≥1000 chunks

**Precondition:** Qdrant collection empty (or not yet created).

```bash
(
  set -a; source .env; set +a
  ./gradlew :backend:bootRun \
  --args="--spring.profiles.active=localai,ingest --ingest.async=false"
)
```

In a parallel terminal while ingestion runs:

```bash
# Health must respond immediately (ingestion is on a virtual thread)
curl http://localhost:8080/actuator/health

# After "Ingestion complete" log appears, check stored count
curl -s 'http://localhost:6333/collections/devrag_oai_1536' | python3 -m json.tool | grep points_count
```

**Expected:** `"points_count": 1689` (or similar ≥1000). `indexed_vectors_count` will be 0 — normal,
Qdrant only builds HNSW index above `indexing_threshold: 10000`.

---

## (c) Idempotent re-run

**Precondition:** (b) already ran, Qdrant has chunks.

```bash

(
  set -a; source .env; set +a
 ./gradlew :backend:bootRun \
  --args="--spring.profiles.active=localai,ingest --ingest.async=false"
)
```

**Expected:** `Ingestion complete: 309 files, 0 chunks dispatched, 1689 skipped`. Logs flood with
`skip: already exists id=...`. Zero OpenAI calls made — zero cost.

---

## (d) Async path via Kafka

**Precondition:** Clean Qdrant + `.env` loaded (needs real `OPENAI_API_KEY`).

```bash
# Cleanup first
curl -X DELETE http://localhost:6333/collections/devrag_oai_1536

# Load env and run
(
  set -a; source .env; set +a
  ./gradlew :backend:bootRun \
    --args="--spring.profiles.active=localai,ingest --ingest.async=true"
)
```

**Expected:**
- Producer logs: `Published chunk id=... to quarkus.docs.chunks`
- Consumer logs: `Embedded and wrote chunk id=...`
- Redpanda Console (`http://localhost:8085`) shows `quarkus.docs.chunks` offset advancing, then consumer lag dropping to 0
- Final Qdrant `points_count` same as (b)

---

## (f) DLT — force consumer failures

**Precondition:** Qdrant collection MUST be empty (otherwise producer pre-check skips all chunks
before they reach Kafka, consumer never runs, DLT stays empty).

```bash
# 1. Wipe Qdrant
curl -X DELETE http://localhost:6333/collections/devrag_oai_1536

# 2. Run with bad OpenAI key
OPENAI_API_KEY=bad-key \
  ./gradlew :backend:bootRun --no-configuration-cache \
  --args="--spring.profiles.active=localai,ingest \
          --ingest.async=true \
          --spring.ai.vectorstore.qdrant.initialize-schema=false \
          --ingest.embed-guard.enabled=false"

# 3. After consumer exhausts retries, check DLT
docker exec devrag-redpanda-1 rpk topic consume quarkus.docs.chunks.dlt --num 1
```

**Expected:**
- Consumer logs show `401 Unauthorized` from OpenAI, then retry attempts, then DLT routing
- `rpk topic consume` returns a JSON chunk payload
- Redpanda Console shows messages in `quarkus.docs.chunks.dlt`
- Qdrant `points_count` remains 0 (nothing was written)

---

## Day 3 — manual verification

### 1. Preconditions
- `docker-compose up -d` (qdrant, redpanda, redpanda-console)
- Qdrant has ≥1715 points: `curl -s localhost:6333/collections/devrag_oai_1536 | jq .result.points_count`
- `ANTHROPIC_API_KEY` exported in shell
- App: `./gradlew :backend:bootRun --args='--spring.profiles.active=localai'`

### 2. Smoke test
```bash
curl -s -X POST localhost:8080/api/query \
  -H 'Content-Type: application/json' \
  -H 'X-Correlation-Id: smoke-1' \
  -d '{"query":"How do I configure HTTPS in Quarkus?"}' | jq
```
Expect: answer mentions `quarkus.http.ssl-*` properties; `citations[]` has ≥1 entry; each `citation.url` is a `github.com/quarkusio/quarkus/blob/3.36.0/...` link; response header `X-Correlation-Id: smoke-1`.

### 3. Inspect the data
a) Qdrant dashboard: http://localhost:6333/dashboard → open `devrag_oai_1536` → click any point.
   Copy the `doc_content` field. Re-send it as a query. Expect that point to appear in the top 3 results with score ≥ 0.7. Exact-text-as-query rarely reaches 0.95+ because the chunk contains more text than the query and OpenAI uses an asymmetric query/passage embedding space.
b) App logs: `grep smoke-1 <stdout>` — expect ID in: CorrelationIdFilter (incoming), RagService (orchestration), QdrantRetrievalService (retrieve call), and the line logging chunks retrieved.

### 4. Debug trail (IDE breakpoints)
Start: `./gradlew :backend:bootRun --debug-jvm` (suspends on 5005).
Attach IntelliJ: Run → Edit Configurations → Remote JVM Debug → localhost:5005 → Debug.

Bp 1: `QueryController.query(QueryRequest)` — inspect: request body, `MDC.get("correlationId")`
Bp 2: `RagService.answer(QueryRequest)` — inspect: constructed `Prompt` object, format string from `BeanOutputConverter`
Bp 3: `QdrantRetrievalService.retrieve(...)` — inspect: query text, returned `List<RetrievedChunk>`, score distribution
Bp 4: `BeanOutputConverter.convert(String)` — inspect: raw LLM JSON string, parsed `LlmRagAnswer`
Bp 5: `CitationHydrator.hydrate(...)` — inspect: index → Document mapping, dropped indices if any
Bp 6: return point in `RagService` — inspect: assembled `QueryResponse`, metadata timings

### 5. Edge cases
a) Out-of-scope:
```bash
curl -s -X POST localhost:8080/api/query -H 'Content-Type: application/json' \
  -d '{"query":"Who won the 2024 World Series?"}' | jq
```
Expect: answer text contains "documentation does not cover this" (or similar canned response); `citations: []`.

b) Invalid input:
```bash
curl -s -i -X POST localhost:8080/api/query -H 'Content-Type: application/json' -d '{"query":""}'
```
Expect: HTTP 400 with validation message.

c) Force LLM JSON parse failure: edit `prompts/rag-system.md` to remove the `{format}` placeholder, re-run smoke. Expect: HTTP 200, answer present (best effort), `metadata.warnings` contains `"structured-output-parse-failed"`.

d) Invalid API key: `ANTHROPIC_API_KEY=invalid ./gradlew bootRun` → smoke test. Expect: HTTP 5xx; correlation ID in logs; no stack trace in response body.

### 6. Comprehension prompts
Answer these in your own words before declaring Day 3 done:
1. Why does the LLM return `citedSourceIndices` (integers) instead of full Citation objects? What class of bug does that prevent?
2. Trace the path of a single chunk from its .adoc file (Day 2) to JSON response (Day 3). How many serialization boundaries does it cross?
3. Why does `agent` own the `DocumentRetriever` adapter and not `retrieval`?
4. The RAG advisor is attached to ChatClient as a default advisor. What's the request flow when an advisor is present vs absent? Read one Spring AI advisor source file.

## Day 4 — manual verification

### 1. Preconditions
- `docker compose up -d qdrant`; corpus present in the collection matching the profile
  (`devrag_oai_1536` for `localai`, `devrag_bge_384` for `local`).
- Embedding backend: `localai` → `OPENAI_API_KEY`; `local` → Ollama (`ollama serve` +
  `ollama pull all-minilm`).
- `ANTHROPIC_API_KEY` exported (`set -a; source .env; set +a`). JDK 25 on PATH (jar/Claude Desktop).
- HTTP: `./gradlew :backend:bootRun --args='--spring.profiles.active=localai,mcp-http'`
- stdio: `./gradlew :backend:bootJar` → `backend/build/libs/backend.jar` wired into Claude Desktop.

### 2. Smoke test
HTTP — `initialize` handshake (captures the session id), then `tools/list`:
```bash
SID=$(curl -s -D - -o /dev/null -X POST localhost:8080/mcp \
  -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"curl","version":"1"}}}' \
  | awk -F': ' 'tolower($1)=="mcp-session-id"{print $2}' | tr -d '\r')
curl -s -X POST localhost:8080/mcp -H 'Content-Type: application/json' \
  -H 'Accept: application/json, text/event-stream' -H "Mcp-Session-Id: $SID" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
```
Expect both `answer_question` and `search_docs`. (Or MCP Inspector:
`npx @modelcontextprotocol/inspector` → `http://localhost:8080/mcp`, **Tools** tab.)

### 3. Inspect the data
- `answer_question` (`tools/call`) → Markdown: body with inline `[1] [2]` markers + a
  `**Sources:**` footer; the inline numbers match the footer numbers (1-based, ADR-009 D9.3).
- `search_docs` → JSON array `[{title, snippet, url, score, chunk_id}]`.
- Logs: each call carries a `correlationId`. For `answer_question` the **same** id appears on
  the `ai-advisor-N` retrieval thread *and* the `tomcat-handler` tool thread — cross-thread MDC
  propagation (Day-3 `Hooks.enableAutomaticContextPropagation()` machinery) through the MCP path.

### 4. Debug trail (IDE breakpoints)
`./gradlew :backend:bootRun --args='--spring.profiles.active=localai,mcp-http' --debug-jvm` (5005), attach IntelliJ.

Bp 1: `AnswerQuestionMcpTool.answer(...)` — inspect injected `McpMeta`, `query`, `topK`.
Bp 2: `BareMcpToolRegistrar.handle(...)` — inspect `CallToolRequest.arguments()` / `.meta()`.
Bp 3: `McpCorrelation.withCorrelationId(...)` — confirm `_meta` read vs UUID fallback.
Bp 4: `QdrantRetrievalService.retrieve(...)` — confirm `correlationId` present on the advisor thread.
Bp 5: `CitationHydrator.hydrate(...)` — confirm 1-based `idx → documents.get(idx - 1)` mapping.

### 5. Edge cases
a) Client omits `_meta.correlationId` → generated UUID in logs. Send `tools/call` with
   `"_meta":{"correlationId":"manual-123"}` → that id appears instead (native `_meta`, no asymmetry).
b) Missing embedding backend at startup → `vectorStore` bean fails (`/api/embed` or Qdrant refused).
c) Fat jar under a serving profile: previously crashed on `AsciiDocLoader` JRuby init; fixed by
   `@Profile({"produce","consume"})` gating. Confirm
   `java -jar backend/build/libs/backend.jar --spring.profiles.active=localai,mcp-stdio` starts clean.
d) `citedSourceIndex` out of `[1, size]` → dropped with a WARN, no footer entry.
e) stdio stdout discipline: every stdout line is JSON-RPC; logs go to stderr. A single non-JSON line
   breaks the client parser (invariant #17).

### 6. Comprehension prompts
Answer in your own words before declaring Day 4 done:
1. Why are MCP tools stateless while REST keeps memory? (ADR-004, invariant #1)
2. What does the bare-SDK `search_docs` registration demonstrate that `@McpTool` discovery hides?
   (ADR-012 D12.3; DESIGN.md §4 "what the starter abstracts" table)
3. How does the `correlationId` reach the `ai-advisor-N` thread from an MCP tool call?
4. Why did the fat jar crash on `AsciiDocLoader` when `bootRun` didn't? (JRuby gem resolution in the
   nested boot-jar layout — Issue B.)
5. Why must the inline `[n]` markers and `citedSourceIndices` share one numbering base? (ADR-009 D9.3)

### Notes / follow-ups
- `_meta` verified native in Spring AI M7 (`AbstractMcpToolMethodCallback` → `McpMeta`).
- `topK` deferred to Day 5 (PLAN.md Day 5 DoD): accepted by `answer_question`, not yet honored by
  retrieval; absent from `search_docs`.
- Inline `[n]` markers + 1-based alignment: `prompts/rag-system.md` (instructions 4–8),
  `RagConfiguration`, `CitationHydrator` (ADR-009 D9.3).
- **Open — Issue B:** `asciidoctorj`/JRuby fails inside the Boot fat jar
  (`LoadError: no such file to load -- asciidoctor`); affects the ingestion *job*
  (`produce`/`consume` via `java -jar`), not MCP/REST serving. → Day-9 deploy.

## Day 5 — manual verification

### 1. Preconditions
- Infra: `docker compose up -d qdrant ollama ollama-init` → `docker compose wait ollama-init`
  (auto-pulls `all-minilm`, 384d).
- Corpus ingested into `devrag_bge_384` (Day-2 ingest pipeline).
- `ANTHROPIC_API_KEY` exported (`set -a; source .env; set +a`). `local` profile uses
  Ollama for embeddings (no OpenAI key needed).
- App: `./gradlew :backend:bootRun --args='--spring.profiles.active=local,mcp-http' 2>&1 | tee bootrun.log`

### 2. Smoke test
Drive each of the three router branches with one `curl` apiece. The correlation header
makes each request greppable; `tee bootrun.log` captures the dev-pattern lines.
```bash
# BROAD (no topK) — router classifies → topK=10
curl -sS -X POST localhost:8080/api/query \
  -H 'Content-Type: application/json' -H 'X-Correlation-Id: broad-1' \
  -d '{"query":"What is Quarkus?"}'

# SPECIFIC (no topK) — router classifies → topK=3
curl -sS -X POST localhost:8080/api/query \
  -H 'Content-Type: application/json' -H 'X-Correlation-Id: spec-1' \
  -d '{"query":"Set quarkus.http.port to 9090"}'

# EXPLICIT topK — router skips classify
curl -sS -X POST localhost:8080/api/query \
  -H 'Content-Type: application/json' -H 'X-Correlation-Id: expl-1' \
  -d '{"query":"anything","topK":7}'
```
Expected response body: `metadata.warnings` is `[]` for all three (prompt instruction #2
now wraps the canned "not covered" sentence inside JSON). Response shape unchanged from
Day 3.

**MCP path (closes the Day-4 `topK` deferral).** `answer_question` accepts the same
optional `topK` and the tool delegates to `RagService.answer(query, topK)` — the
identical advisor-context write happens, so the explicit branch is exercised by both
transports. Verify with `tools/call`:
```bash
SID=$(curl -sS -D - -o /dev/null -X POST localhost:8080/mcp \
  -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"curl","version":"1"}}}' \
  | awk -F': ' 'tolower($1)=="mcp-session-id"{print $2}' | tr -d '\r')
curl -sS -X POST localhost:8080/mcp \
  -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
  -H "Mcp-Session-Id: $SID" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"answer_question","arguments":{"query":"anything","topK":7},"_meta":{"correlationId":"mcp-expl-1"}}}'
grep mcp-expl-1 bootrun.log    # expect: src=explicit topK=7 on the retriever line (no label, no router-decision line)
```

### 3. Inspect the data
The dev logback pattern carries the routing decision on every line emitted *inside*
the advisor chain:
```
[corr=broad-1 src=router label=BROAD topK=10] - router decision …
[corr=broad-1 src=router label=BROAD topK=10] - Retrieving chunks query='What is Quarkus?' topK=10
[corr=broad-1 src=router label=BROAD topK=10] - Retrieved N chunks correlationId=broad-1
```
Pass criteria:
- `grep broad-1 bootrun.log` shows `src=router label=BROAD topK=10` on both the
  `tomcat-handler-N` router line **and** the `ai-advisor-N` retriever line — the
  same `routing.*` MDC values appearing on a different thread proves
  `ContextRegistry`-backed Reactor propagation works.
- `grep spec-1 bootrun.log` shows `src=router label=SPECIFIC topK=3` symmetrically.
- `grep expl-1 bootrun.log` shows `src=explicit label= topK=7` — empty label is the
  signal that the explicit branch skipped the classifier; no "router decision" line.
- Every retriever line's `topK=N` parameter matches the router's decision — that is
  the seam (ADR-013 D13.1/D13.2) working end-to-end.
- The post-chain summary `answer queryId=… chunks=N citations=N` line has empty
  `src=/label=/topK=` because `PreRetrievalClassificationAdvisor.after()` cleared MDC. By design.

### 4. Debug trail (IDE breakpoints)
`./gradlew :backend:bootRun --args='--spring.profiles.active=local,mcp-http --debug-jvm'`
suspends on 5005; attach IntelliJ.

Bp 1: `PreRetrievalClassificationAdvisor.before(...)` — step through the three branches: inspect
`request.context()` on entry vs the returned `mutate().context(ctx).build()`.
Bp 2: `QueryClassifier.classify(...)` — inspect the rendered system prompt and the
parsed `RoutingDecision`. Confidence + rationale are LLM output; label drives topK.
Bp 3: `RetrievalServiceDocumentRetriever.retrieve(Query)` — inspect
`query.context()` for `routing.topK`; step into `resolveTopK(...)` to confirm the
defensive fallback path.
Bp 4: `PreRetrievalClassificationAdvisor.after(...)` — confirm `MDC.remove` on each routing key.

### 5. Edge cases
a) **Router disabled.** Restart with `--app.rag.router.enabled=false`. Same three
   curls. Grep should show `src=default` (no topK, no label). Retriever falls back
   to `app.rag.top-k` (default 5). Caller's `topK=7` on `expl-1` is still honored
   (still written to context by `RagService`), but logs show `src=default` because
   the disabled branch unconditionally stamps it. Acceptable; documented in ADR-013.

b) **Classifier API failure / parse failure.** Mock by exporting an invalid
   `ANTHROPIC_API_KEY` and curling `broad-1`. Expect a WARN
   `router-classify-parse-failed query='…'` and `src=router label=SPECIFIC topK=3`
   (fail-safe default — narrower is safer).

c) **Out-of-range `topK`.** `curl … -d '{"query":"x","topK":999}'` → REST bean
   validation returns 400 (Day-5 `@Max(50)`). On MCP, the tool clamps to
   `[1, MAX_TOP_K=50]` before reaching the advisor.

d) **Classifier-smoke profile.** `./gradlew :backend:bootRun
   --args='--spring.profiles.active=local,mcp-http,classifier-smoke'` should log
   `classifier-smoke raw='…'` once at startup (Haiku response to "Is Quarkus
   reactive?"). Validates the bean wiring without REST traffic.

### 6. Comprehension prompts
Answer in your own words before declaring Day 5 done:
1. Why is the precedence enforced at *write-time* in the router, not at *read-time*
   in the retriever? What would break if the retriever tried to enforce it?
2. What does `routing.source` buy you that `routing.topK` alone doesn't?
3. Walk through what carries the `routing.topK` value from `tomcat-handler-N` to
   `ai-advisor-N`. Name every layer (advisor, RAA, `ContextRegistry`, Reactor hook).
4. Two classifier-driven `ChatClient` consumers now use the single Anthropic
   `ChatModel`. What does `spring.ai.model.chat=anthropic` actually disambiguate?
5. ADR-013 D13.6 moved a smoke runner out of `DevRagApplication` into a profile-gated
   component. What test failure surfaced the bug?

### Notes / follow-ups
- The `routing.*` MDC values are scoped to the advisor chain (cleared in
  `after()`); they do not appear on the post-chain `RagService.answer queryId=…`
  summary line. Move cleanup to a `CorrelationIdFilter`-style outer `finally` if
  you want them on the summary line too. Trade-off documented in ADR-013 D13.5.
- Prompt instruction #2 (`rag-system.md`) was rewritten to wrap the canned "not
  covered" sentence inside JSON. Before that, ~30% of "not covered" responses
  raised `structured-output-parse-failed` because the LLM emitted the raw sentence.
- Spring AI bumped M7 → M8 mid-day. One API surprise:
  `ChatClient.Builder.defaultOptions(...)` now takes a `ChatOptions.Builder`
  (consumed late), not a built `ChatOptions`. See `ChatClientConfiguration`.
- Local embedding model swapped: `bge-small-en-v1.5` (HF-only, hangs `ollama pull`)
  → `all-minilm` (officially in Ollama's library, same 384d). Collection name
  `devrag_bge_384` retained for stability. See ADR-003.

### Corpus baseline reproducer (re-run after Day 6)
Keep one cheap query as a fixed reproducer. If it still returns "not covered" after
Day 6's multi-hop landing, the issue is **corpus topical alignment**, not retrieval
orchestration — Day 6 won't fix that and the failure points at an ingestion / chunking
follow-up, not multi-hop tuning.
```bash
curl -sS -X POST localhost:8080/api/query \
  -H 'Content-Type: application/json' -H 'X-Correlation-Id: baseline-day5' \
  -d '{"query":"What is Quarkus?"}'
# Day 5 (today): chunks=3, answer="not covered" — chunks retrieved but not topically aligned.
# Day 6 expectation: same query, chunks ≥ Day-5 count via decomposition + fusion; if still
#                    "not covered", investigate corpus, not router/multi-hop.
```

---

## Day 6 — manual verification

### 1. Preconditions
- Infra: `docker compose up -d qdrant ollama ollama-init` → `docker compose wait ollama-init`
  (auto-pulls `all-minilm`, 384d).
- Corpus ingested into `devrag_bge_384` (Day-2 ingest pipeline).
- `ANTHROPIC_API_KEY` exported (`set -a; source .env; set +a`). The decomposer reuses the
  Day-5 Haiku `@Qualifier("classifier")` bean — same key, no new credential.
- App: `./gradlew :backend:bootRun --args='--spring.profiles.active=local,mcp-http' 2>&1 | tee bootrun.log`

### 2. Smoke test

**Smoke #1 — Day-5 regression guard (run this FIRST).** Prove that disabling multi-hop
globally reproduces *exact* Day-5 behavior. This is the single most valuable step: if
multi-hop ever silently breaks Day-5 retrieval, this catches it.
```bash
# Boot (or restart) with multi-hop OFF, then:
# ./gradlew :backend:bootRun --args='--spring.profiles.active=local,mcp-http --app.rag.multihop.enabled=false'
curl -sS -X POST localhost:8080/api/query \
  -H 'Content-Type: application/json' -H 'X-Correlation-Id: mh-off-1' \
  -d '{"query":"How do I configure HTTPS in Quarkus?"}'
```
Pass criteria (Day-5 shape preserved):
- Response JSON has **no** `metadata.multihop` block.
- `grep mh-off-1 bootrun.log` shows `mh=0` on **every** line (decomposer never ran).
- Same `routing.label` / `routing.topK` / `src` behavior as Day-5 dev-runbook §3 (the
  router still classifies broad/specific normally).
- Same chunk count as the equivalent Day-5 query — multi-hop disabled is a pure passthrough.

The remaining three run with multi-hop **on** (the default, so a plain boot):

```bash
# COMPOSITIONAL broad query — expect 3-4 sub-queries fused
curl -sS -X POST localhost:8080/api/query \
  -H 'Content-Type: application/json' -H 'X-Correlation-Id: mh-comp-1' \
  -d '{"query":"How do I configure a datasource and use it with Hibernate ORM Panache?"}'

# ATOMIC query — expect bypass: multihop.enabled=false in the response, mh ≤ 1
curl -sS -X POST localhost:8080/api/query \
  -H 'Content-Type: application/json' -H 'X-Correlation-Id: mh-atomic-1' \
  -d '{"query":"What is the default value of quarkus.http.port?"}'

# EXPLICIT topK — router skips classify, but the decomposer STILL runs
curl -sS -X POST localhost:8080/api/query \
  -H 'Content-Type: application/json' -H 'X-Correlation-Id: mh-expl-1' \
  -d '{"query":"How do I secure a Quarkus app with JWT and test it?","topK":7}'
```
Expectations:
- `mh-comp-1`: response has a `metadata.multihop` block with 2-4 `subQueries`;
  `preFusionCount ≥ postFusionCount` (fusion deduped/capped); `mh=N` (N>1) on fan-out lines.
- `mh-atomic-1`: **no** `multihop` block (single sub-query → bypass); `mh=1` or `mh=0`.
- `mh-expl-1`: `src=explicit topK=7` on the parent path (router skipped), **but** a
  `multihop` block is present if the decomposer split it — explicit topK and multi-hop are
  orthogonal. Each sub-query's retriever line shows `src=multihop-sub topK=5`.

### 3. Inspect the data
```bash
# Response metadata: the multihop block (jq)
curl -sS … -d '{"query":"…datasource and Panache…"}' | jq '.metadata.multihop'
# → { "subQueries": ["…","…"], "preFusionCount": N, "postFusionCount": M }

# Logs: mh= field on the dev pattern + fan-out lines
grep mh-comp-1 bootrun.log
# [corr=mh-comp-1 src=router label=BROAD topK=10 mh=2] - multihop retrieve subQueries=2 preFusion=N postFusion=M
# each sub-query's inner retrieval: src=multihop-sub topK=5
```
Pass criteria:
- `preFusionCount` = sum of per-sub result sizes; `postFusionCount` = after RRF dedupe+cap
  (≤ `post-fusion-cap`, default 10). `preFusionCount ≥ postFusionCount` whenever any chunk
  was shared across sub-queries or the cap bit.
- Each sub-query retriever line reads `src=multihop-sub topK=5` (D6.4 honesty stamp), proving
  per-sub topK came from multi-hop config, not the parent's classifier verdict.
- **Caveat (`mh=` on the summary line):** the post-chain `answer queryId=…` summary line shows
  `mh=0` because `PreRetrievalClassificationAdvisor.after()` clears `multihop.*` MDC (same
  design as Day-5 `routing.*`, ADR-013 D13.5). The `mh=N` value is on the *retrieval/fan-out*
  lines, which is where it matters. Day-5 greps that were format-strict will now see an extra
  `mh=…` field in the bracket — adjust any exact-match grep accordingly.

### 4. Debug trail (IDE breakpoints)
`./gradlew :backend:bootRun --args='--spring.profiles.active=local,mcp-http --debug-jvm'`
suspends on 5005; attach IntelliJ.

Bp 1: `QueryDecomposer.decompose(...)` — inspect the rendered prompt and parsed
`Decomposition`; confirm the truncation/fail-safe paths (atomic → single-element list).
Bp 2: `PreRetrievalClassificationAdvisor.before(...)` parallel section — set a breakpoint
on the `CompletableFuture.allOf(...).join()`; inspect that both futures are in flight
(router + decomposer) on virtual threads before the join returns. Confirms parallelism.
Bp 3: `MultiQueryDocumentRetriever.retrieve(Query)` — inspect `query.context()` for
`multihop.enabled` + `multihop.subQueries`; step into the fan-out loop and confirm N
`subQueryFrom(...)` Query objects each carry `routing.topK=perSubTopK` and
`routing.source=multihop-sub`.
Bp 4: `RrfFuser.fuse(...)` — inspect the per-id accumulator scores; confirm a chunk present
in multiple lists outranks one present in a single list, and `rrf_score` lands in metadata
(not `Document.score`).

### 5. Edge cases
a) **Multi-hop disabled globally.** `--app.rag.multihop.enabled=false` → smoke #1 above.
   Decomposer never invoked; wrapper always delegates to the inner retriever.
b) **Decomposer LLM failure.** Export an invalid `ANTHROPIC_API_KEY` (or break the prompt) and
   curl `mh-comp-1`. Expect a WARN `decompose-failed query='…'` and fail-safe to a
   single-element list → `multihop.enabled=false` for that request, retrieval proceeds as
   single-query. The request never breaks.
c) **max-sub-queries truncation.** If the LLM returns >4 sub-queries, expect WARN
   `decompose-over-cap query='…' got=N cap=4; truncating`; only 4 sub-queries fan out.
d) **Identical sub-queries.** If the decomposer emits near-duplicate sub-queries, RRF still
   dedupes by `Document.id` — the same chunk retrieved twice fuses to one entry with a higher
   `rrf_score` (multi-list agreement). No double-counting in the fused list.
e) **Empty retrieval across all sub-queries.** RRF returns `[]`; RAA's `allowEmptyContext=true`
   (ADR-011) lets the LLM produce a graceful "not covered" answer instead of erroring.
   `preFusionCount=0`, `postFusionCount=0`.

### 6. Comprehension prompts
Answer in your own words before declaring Day 6 done:
1. Why is fusion rank-based (RRF) rather than score-based? What goes wrong if you fuse on
   the raw similarity scores from different sub-queries?
2. Why does fusion live in a wrapper `DocumentRetriever` and not in an advisor? What does
   RAA's single retrieve→augment contract have to do with it?
3. Sketch the latency profile of a compositional query vs a single broad query. Where does
   the decomposer round-trip hide, and why is the fan-out ~1 retrieval of wall-clock?
4. Re-run the Day-5 corpus-baseline reproducer ("What is Quarkus?") with multi-hop on. Did
   the chunk count / answer change? What does each outcome tell you (multi-hop helped vs
   corpus topical-alignment issue)?

### Notes / follow-ups
- `mh=` on the post-chain summary line is `0` by design (MDC cleared in `after()`); see §3
  caveat and ADR-013 D13.5. If Day-8 per-request metrics need it later, the snapshot-restore
  pattern (CLAUDE.md §12) applies to `multihop.*` exactly as to `routing.*`.
- `RrfFuser` copies metadata into a fresh map before adding `rrf_score` — `Document.mutate()`
  shares the original metadata reference, so writing through it would leak into the input doc
  (regression-tested in `RrfFuserTest.fuse_doesNotMutateInputAndPreservesScore`).

## Day 7 — manual verification

### 1. Preconditions
- Infra + corpus: same as Day 6 (Qdrant up, corpus ingested into the active collection).
- `ANTHROPIC_API_KEY` exported (`set -a; source .env; set +a`).
- Backend: `./gradlew :backend:bootRun --args='--spring.profiles.active=local,mcp-http' 2>&1 | tee bootrun.log`
  (or `localai,mcp-http` for the OpenAI-embeddings local variant — match the ingested collection).
- Frontend: `cd frontend && npm install && npm run dev` → Vite on `http://localhost:5173`.
  The backend's default `CORS_ALLOWED_ORIGIN` already allows that origin.

### 2. Smoke test

**Smoke #1 — Day-6 regression guard (run FIRST).** The sync endpoint must be byte-for-byte
Day-6 behavior; the streaming work must not have touched it.
```bash
curl -sS -X POST localhost:8080/api/query \
  -H 'Content-Type: application/json' -H 'X-Correlation-Id: d7-sync-1' \
  -d '{"query":"How do I configure HTTPS in Quarkus?"}' | jq '{answer, citations: (.citations|length), multihop: .metadata.multihop}'
```
Pass: same shape as Day 6 (`answer` + hydrated `citations` + optional `multihop` block). Still
`BeanOutputConverter` JSON under the hood — no `CITED:` text leaks into `answer`.

**Smoke #2 — streaming endpoint.** Raw SSE frames; watch `event: token` deltas arrive, then a
single `event: citations`.
```bash
curl -N -sS -X POST localhost:8080/api/query/stream \
  -H 'Content-Type: application/json' -H 'X-Session-Id: smoke-sess-1' \
  -d '{"query":"What is Quarkus?"}'
```
Pass: a sequence of `event:token` / `data:<prose>` frames (clean prose, **no** `{"answer"` JSON,
**no** `CITED:` line), then one `event:citations` / `data:[…]` frame. No `event:warning` on a
well-formed answer.

**Smoke #3 — memory across two requests (same session).** The second request must see the first.
```bash
curl -N -sS -X POST localhost:8080/api/query/stream -H 'Content-Type: application/json' \
  -H 'X-Session-Id: mem-1' -d '{"query":"What is Quarkus Panache?"}'
curl -N -sS -X POST localhost:8080/api/query/stream -H 'Content-Type: application/json' \
  -H 'X-Session-Id: mem-1' -d '{"query":"How do I paginate with it?"}'
```
Pass: the second answer resolves "it" → Panache (the window carried the first exchange). Repeat
with a **different** `X-Session-Id` on the second call → "it" is unresolved/asks for context
(no shared memory).

**Smoke #4 — MCP unchanged (no memory).** `answer_question` still works and is stateless
(Day-4 contract). Via Claude Desktop or an MCP client, call `answer_question` twice with a
follow-up "it" question — the second must NOT resolve "it" (the tool has no server memory).

### 3. Inspect
- **Frontend e2e:** at `http://localhost:5173`, type a question → tokens stream into the
  assistant bubble, then a "Sources" footer appears. DevTools → Network → the
  `/api/query/stream` request shows `text/event-stream` and a streaming response body.
- **Session id:** DevTools → Application → Session Storage → `devrag.sessionId` is a UUID;
  it is sent as `X-Session-Id` on each request and survives reloads, resets on a new tab.
- **Log bracket:** `grep d7-sync-1 bootrun.log` (sync) vs a stream correlation id — stream
  lines carry `stream=true sess=<id>`; sync lines `stream=false`. The keys propagate onto the
  `ai-advisor-N` / `boundedElastic` retrieval threads (same Reactor seam as `corr`/`routing`).

### 4. Debug trail (IDE breakpoints)
`./gradlew :backend:bootRun --args='--spring.profiles.active=local,mcp-http --debug-jvm'` (5005).

- Bp 1: `CorrelationIdFilter.doFilterInternal(...)` — confirm `correlationId`, `session.id`
  (from `X-Session-Id`), and `streaming` (from the path) are all put into MDC before the chain
  runs, and removed in the `finally`. The controller itself sets no MDC.
- Bp 2: `RagService.streamAnswer(...)` `.handle(...)` lambda — watch the buffer accumulate; the
  delta that first makes the buffer contain `\nCITED:` flips `citedReached` and stops emitting.
- Bp 3: `RagService.citationEvents(...)` — the stream-completion citation parse; inspect the
  regex match group and the hydrated `Citation` list (the terminal `citations` event).
- Bp 4: `MessageChatMemoryAdvisor.before/after` — on the second same-session request, confirm
  the retrieved history contains the first exchange; on an MCP call, confirm the advisor is
  absent from the chain.
- Bp 5: frontend `sseClient.ts` `parseFrame` — set a breakpoint and confirm `data:` is sliced
  with no trimming (prose whitespace preserved) and the discriminated `SseEvent` is built.

### 5. Edge cases
a) **No session id.** Omit `X-Session-Id` → stateless (no memory advisor selection); two such
   requests do not share context. `sess=` is blank in the log bracket.
b) **LLM error mid-stream.** Break `ANTHROPIC_API_KEY` and hit `/api/query/stream` → an
   `event:error` frame, then the Flux completes (no hang, no half-open SSE).
c) **Missing/malformed `CITED:` line.** If the model omits or mangles the citation line →
   `event:citations` with `data:[]` + `event:warning` `data:citation-line-missing`. The prose
   tokens still streamed fine.
d) **CORS preflight (allowed).** `curl -i -X OPTIONS localhost:8080/api/query/stream -H 'Origin: http://localhost:5173' -H 'Access-Control-Request-Method: POST'`
   → `200` + `Access-Control-Allow-Origin: http://localhost:5173`.
e) **CORS preflight (rejected).** Same with `-H 'Origin: https://evil.example.com'` → `403`
   (Invalid CORS request). `/mcp` is not CORS-mapped at all.
f) **sessionStorage cleared mid-conversation.** In the UI, clear Session Storage (or open a new
   tab) → a fresh `devrag.sessionId` is minted, memory resets, "it" no longer resolves.

### 6. Comprehension prompts
Answer in your own words before declaring Day 7 done:
1. Why does returning `Flux<ServerSentEvent>` from a `@RestController` work **without** a
   WebFlux runtime? What component bridges it, and what server is actually running?
2. Why does the delimited `CITED:` streaming format preserve ADR-009, where streaming the
   `BeanOutputConverter` JSON would not? What is the trade you accepted?
3. Why is `MessageChatMemoryAdvisor` ordered **between** classification (-100) and retrieval
   (0) — not before classification, not after retrieval?
4. What would happen if MCP `answer_question` accidentally received the default (memory)
   `ChatClient`, and how does the invariant-#16 promotion (D7.4) prevent it?

### Notes / follow-ups
- The `mvc-async-` virtual-thread executor (`WebMvcAsyncConfig`) replaces MVC's default
  async `SimpleAsyncTaskExecutor`; without it the boot log warns "not suitable for production".
  Boot's `applicationTaskExecutor` is unavailable (backed off by the multi-hop `Executor`).
- All request-scoped MDC (`correlationId`, `session.id`, `streaming`) is set and cleared in
  one place — `CorrelationIdFilter` (`session.id` from `X-Session-Id`, `streaming` from the
  request path). The streaming Flux's reactor threads are cleaned by automatic context
  propagation (the registered `ThreadLocalAccessor` resets each key per signal), the same
  mechanism that already carries `correlationId` — so no per-Flux `doFinally` cleanup is
  needed. Verified in `output.txt`: `sess=`/`stream=true` resolve on `boundedElastic`/
  `ai-advisor` threads, and no stale values leak onto unrelated log lines.