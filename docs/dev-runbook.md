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
