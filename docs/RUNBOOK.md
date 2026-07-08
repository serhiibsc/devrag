# DevRAG — Runbook (local dev + deploy)

Local development (infra, ingest, MCP verification) and the Cloud Run deploy, in one place.

## Profiles & infrastructure

| Profile | Embeddings | Qdrant | Quarkus collection | Drama collection |
|---|---|---|---|---|
| `local` | Ollama **bge-m3** (1024d) | localhost:6334 (plaintext) | `devrag_bge_m3_1024` | `devrag_drama_1024` |
| `localai` | OpenAI 1536d | localhost:6334 (plaintext) | `devrag_oai_1536` | `devrag_drama_1536` |
| `cloud` | OpenAI 1536d | Qdrant Cloud :6334 (**TLS**) | `devrag_oai_1536` | `devrag_drama_1536` |

Ingest profiles: `produce` (+`consume`) drive `IngestRunner`; `ingest.async=false` (the default) runs
the whole pipeline **in-process** — no Kafka needed. Compose an env profile with `produce`, e.g.
`local,produce`.

```bash
docker compose up -d          # Qdrant (:6333 REST / :6334 gRPC) + Ollama + Redpanda + Redis
ollama pull bge-m3            # the local embedding model (once)
./gradlew :backend:bootJar    # backend/build/libs/backend.jar (DevTools-free — required for ingest)
```

> **⚠️ Env vars outrank profile YAML.** Spring relaxed binding lets a shell
> `SPRING_AI_VECTORSTORE_QDRANT_*` var override the profile's Qdrant host/port/tls/collection. So a
> stale cloud override from a prior cloud ingest will hijack a `local` run (and a missing
> `USE_TLS=true` makes a cloud run talk **plaintext to a TLS endpoint** → `404 page not found`). When
> switching between cloud and local, `unset` them first or use a fresh terminal.

## Local ingest

```bash
# Clear any cloud overrides so `local` really targets localhost
unset SPRING_AI_VECTORSTORE_QDRANT_HOST SPRING_AI_VECTORSTORE_QDRANT_API_KEY \
      SPRING_AI_VECTORSTORE_QDRANT_PORT SPRING_AI_VECTORSTORE_QDRANT_USE_TLS \
      SPRING_AI_VECTORSTORE_QDRANT_COLLECTION_NAME

# Quarkus → devrag_bge_m3_1024 (local profile default collection)
java -jar backend/build/libs/backend.jar \
  --spring.profiles.active=local,produce --spring.main.web-application-type=none \
  --ingest.corpus=quarkus 2>&1 | tee logs/ingest-quarkus-local.log

# Shakespeare → devrag_drama_1024 (collection override + data dir)
java -jar backend/build/libs/backend.jar \
  --spring.profiles.active=local,produce --spring.main.web-application-type=none \
  --ingest.corpus=drama --ingest.drama.dir=data/folger \
  --spring.ai.vectorstore.qdrant.collection-name=devrag_drama_1024 2>&1 | tee logs/ingest-drama-local.log
```

Web-less boot stays up — **Ctrl-C after `Ingestion complete`**. Ingest is idempotent (deterministic
point IDs), so an interrupted run just fills gaps on re-run. `EmbedDimGuard` asserts the collection's
`_<dim>` suffix against the model at boot, so a wrong dim fails fast.

## Hybrid (dense + BM25) blue-green migration — ADR-017 D3

One corpus at a time: re-ingest into `_h` → validate → flip serving → retire. The live collection is
never touched. All three flags are required — `HybridUpsertWriter` fails fast on a non-`_h`
collection, and a forgotten `initialize-schema=false` mis-creates a dense-only collection (also
caught, loudly, at boot).

```bash
# 1. Re-ingest drama into the hybrid collection (local; ~6.7k chunks, free via Ollama)
java -jar backend/build/libs/backend.jar \
  --spring.profiles.active=local,produce --spring.main.web-application-type=none \
  --ingest.corpus=drama --ingest.drama.dir=data/folger \
  --ingest.hybrid.enabled=true \
  --spring.ai.vectorstore.qdrant.collection-name=devrag_drama_1024_h \
  --spring.ai.vectorstore.qdrant.initialize-schema=false 2>&1 | tee logs/ingest-drama-hybrid-local.log

# 2. Validate: point count matches the dense collection, then dense-vs-hybrid recall
curl -s http://localhost:6333/collections/devrag_drama_1024_h | python3 -m json.tool | grep points_count
./gradlew :backend:test --tests 'com.devrag.eval.ShakespeareEvalTest.retrievalRecallDiagnostic' \
  -PrunEval --no-configuration-cache
# ... plus a manual search_docs spot-check ("to thine own self be true") — see MCP verification.

# 3. Flip serving: add the corpus to app.rag.hybrid.corpora (application yml / env)
#    APP_RAG_HYBRID_CORPORA=drama   — hybrid corpora ignore the cosine floor (RRF scores), top-K only.

# 4. Retire the old collection once the flip has soaked
curl -X DELETE http://localhost:6333/collections/devrag_drama_1024
```

Quarkus follows the same steps with `--ingest.corpus=quarkus` and
`devrag_quarkus_1024_h` (hybrid naming is uniform — no legacy `bge_m3`/`oai` token). **Cloud:**
same `localai`-profile pattern as "Cloud corpus ingest" below with the `_h` overrides — but first
verify the managed Qdrant cluster is ≥ 1.10 (server-side RRF + IDF; unpinned, check the cloud
console). The sparse encoder is pinned (`SparseVectorEncoderTest`) — if it ever changes, every `_h`
collection must be re-ingested.

> **Quarkus ingest count check (bitten 2026-07-08):** the log must say `Quarkus corpus loaded:
> 438 docs` (+129 config sections → ~8028 chunks). Fewer means a STALE PARTIAL clone cache —
> macOS purges `/var/folders` temp files idle >3 days and the cloner only checks the directory
> exists. Purge and re-run (idempotent): `rm -rf "${TMPDIR}devrag-corpus"`.

## Cleanup / reset

```bash
curl -X DELETE http://localhost:6333/collections/devrag_bge_m3_1024      # drop one collection
docker exec devrag-redpanda-1 rpk topic delete quarkus.docs.chunks quarkus.docs.chunks.dlt  # reset Kafka
docker compose down -v && docker compose up -d                           # full wipe (all volumes)
```

## Check state

```bash
curl -s http://localhost:6333/collections/devrag_bge_m3_1024 | python3 -m json.tool | grep points_count
curl -s http://localhost:6333/collections/devrag_drama_1024  | python3 -m json.tool | grep points_count
open http://localhost:6333/dashboard      # Qdrant UI      ·   open http://localhost:8085   # Redpanda Console
curl http://localhost:8080/actuator/health
```

`indexed_vectors_count: 0` is normal — Qdrant only builds the HNSW index above its
`indexing_threshold`.

## Querying the API

```bash
./gradlew :backend:bootRun --args='--spring.profiles.active=local'   # or localai (match the ingested collection)

curl -s -X POST localhost:8080/api/query -H 'Content-Type: application/json' \
  -d '{"query":"How do I configure HTTPS in Quarkus?"}' | jq
# drama + speaker filter:
curl -s -X POST localhost:8080/api/query -H 'Content-Type: application/json' \
  -d '{"query":"What does Hamlet say about death?","corpus":"drama","filter":{"character":"HAMLET"}}' | jq
# streaming (SSE): POST /api/query/stream with an X-Session-Id header for multi-turn memory.
```

The sync path (`retrieve → augment → synthesize → hydrate citations server-side`):

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant C as QueryController (api)
    participant RS as RagService (agent)
    participant RAA as RetrievalAugmentationAdvisor
    participant RET as RetrievalService (retrieval iface)
    participant QD as Qdrant
    participant LLM as Anthropic Claude
    participant CH as CitationHydrator
    Client->>C: POST /api/query {query, topK?, corpus?, filter?}
    C->>RS: answer(QueryRequest)
    RS->>RAA: prompt + .advisors(ragAdvisor)
    RAA->>RET: retrieve(query, topK, minScore, corpus, filter)
    RET->>QD: embed(query) → ANN search (cosine, topK) → scored Documents
    RAA->>LLM: augmented prompt (system + numbered context + question)
    LLM-->>RAA: JSON {answer, citedSourceIndices}
    RS->>CH: hydrate(indices, documents)   %% n → documents.get(n-1), invariant #14
    CH-->>RS: List<Citation>
    RS-->>Client: 200 {answer, citations, metadata}
```

## MCP — local verification

`answer_question` (Markdown + citations) and `search_docs` (JSON chunks), over stdio (Claude Desktop)
or Streamable HTTP. See [mcp/README.md](mcp/README.md) for the full Claude Desktop setup.

```bash
# HTTP smoke — initialize handshake (captures the session id), then tools/list
java -jar backend/build/libs/backend.jar --spring.profiles.active=local,mcp-http
SID=$(curl -s -D - -o /dev/null -X POST localhost:8080/mcp \
  -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"curl","version":"1"}}}' \
  | awk -F': ' 'tolower($1)=="mcp-session-id"{print $2}' | tr -d '\r')
curl -s -X POST localhost:8080/mcp -H 'Content-Type: application/json' \
  -H 'Accept: application/json, text/event-stream' -H "Mcp-Session-Id: $SID" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'          # expect answer_question + search_docs
# or, no curl: npx @modelcontextprotocol/inspector → http://localhost:8080/mcp
```

**Claude Desktop (stdio):** point `claude_desktop_config.json` at the jar with
`--spring.profiles.active=local,mcp-stdio` (absolute java/jar paths, JDK 25). Under `local`, only
`ANTHROPIC_API_KEY` is needed (Ollama supplies embeddings — keep `ollama serve` running). Fully quit
+ relaunch Claude Desktop, then ask it to *"list your tools"* and to use `answer_question`.

## Debug JVM (remote attach)

```bash
./gradlew :backend:bootRun --debug-jvm     # suspends on :5005 — IntelliJ: Run → Attach to Process
```

---

## Deploy (Cloud Run)

Two scale-to-zero services in `europe-west1`, **keyless CI/CD** (GitHub Actions + Workload Identity
Federation — no SA-key JSON in the repo). All managed services are free-tier.

| Service | What | Deploy |
|---|---|---|
| `devrag-api` | Spring Boot bootJar in a runtime-only image (+ AppCDS for cold starts) | **auto on push to `main`** — [.github/workflows/deploy.yml](../.github/workflows/deploy.yml) (`deploy-api` job) |
| `devrag-ui` | React bundle on nginx; `VITE_API_BASE_URL` baked in at build | **auto on push to `main`** — same workflow (`deploy-ui` job, SHA-tagged image) |

```bash
git push origin main    # → API + UI build and deploy in parallel (~5–7 min)
```

Manual UI fallback (e.g. workflow outage; note it uses the mutable `:v1` tag, not the SHA scheme):

```bash
PROJECT=$(gcloud config get-value project)                   # resolve project so an unset var can't yield a bad image path
gcloud builds submit --config deploy/cloudbuild-ui.yaml .    # build + push UI image
gcloud run deploy devrag-ui --region=europe-west1 \
  --image="europe-west1-docker.pkg.dev/$PROJECT/devrag/devrag-ui:v1"
```

### One-time CI/CD bootstrap (Workload Identity Federation)

Keyless deploys — GitHub Actions impersonates a deployer SA via WIF, no SA-key JSON in the repo. Run
once with `PROJECT`, `PNUM` (project number), and `REPO=<owner>/<repo>` set (the new SA can take a few
seconds to propagate before the IAM bindings resolve):

```bash
gcloud services enable iamcredentials.googleapis.com sts.googleapis.com iam.googleapis.com

# Deployer SA + roles: deploy Cloud Run, push images, act as the runtime SA (devrag-run)
gcloud iam service-accounts create devrag-deployer --display-name="GitHub Actions deployer"
SA=devrag-deployer@$PROJECT.iam.gserviceaccount.com
gcloud projects add-iam-policy-binding $PROJECT --member="serviceAccount:$SA" --role=roles/run.admin
gcloud projects add-iam-policy-binding $PROJECT --member="serviceAccount:$SA" --role=roles/artifactregistry.writer
gcloud iam service-accounts add-iam-policy-binding devrag-run@$PROJECT.iam.gserviceaccount.com \
  --member="serviceAccount:$SA" --role=roles/iam.serviceAccountUser

# WIF pool + GitHub OIDC provider, restricted to your repo
gcloud iam workload-identity-pools create github --location=global --display-name=GitHub
gcloud iam workload-identity-pools providers create-oidc github --location=global \
  --workload-identity-pool=github --issuer-uri="https://token.actions.githubusercontent.com" \
  --attribute-mapping="google.subject=assertion.sub,attribute.repository=assertion.repository" \
  --attribute-condition="assertion.repository=='$REPO'"
gcloud iam service-accounts add-iam-policy-binding $SA --role=roles/iam.workloadIdentityUser \
  --member="principalSet://iam.googleapis.com/projects/$PNUM/locations/global/workloadIdentityPools/github/attribute.repository/$REPO"
```

Then set two GitHub repo **Variables** (Settings → Secrets and variables → Actions → Variables) that
[deploy.yml](../.github/workflows/deploy.yml) reads:

- `WIF_PROVIDER=projects/$PNUM/locations/global/workloadIdentityPools/github/providers/github`
- `DEPLOYER_SA=devrag-deployer@$PROJECT.iam.gserviceaccount.com`

### Managed services + secrets

- **Qdrant Cloud** — vectors (gRPC 6334 + TLS). `QDRANT_HOST` / `QDRANT_API_KEY`.
- **Redis Cloud** — durable chat memory + conversation metadata (RediSearch + RedisJSON). `SPRING_DATA_REDIS_URL`.
- Redpanda is **deferred** in cloud — the one-time ingest runs in-process (`ingest.async=false`), so serving never needs Kafka.
- Secrets live in **Secret Manager**, injected as env vars. First-time GCP bootstrap: see _One-time CI/CD bootstrap_ above.
- The public API is unauthenticated → per-IP rate limit + a global Redis-backed daily quota return HTTP 429 (`app.security.public-api.*`), plus a small `--max-instances`.

### Cloud corpus ingest (one-time, per corpus)

Ingest is **not** part of the deploy. Use the **`localai`** profile (same OpenAI 1536d embeddings; the
`cloud` profile fails fast without serving-only vars like Redis/CORS) and point its Qdrant at the
cloud cluster via `SPRING_AI_VECTORSTORE_QDRANT_*` (OS env outranks the profile YAML). **Run from the
bootJar, not `bootRun`** — DevTools would restart mid-run and close the Qdrant channel.

```bash
# Cloud Qdrant + OpenAI creds from .env. Set ALL FIVE explicitly — especially USE_TLS=true (missing it
# means plaintext gRPC to the TLS endpoint → "404 page not found") and the collection (so a stale
# override can't send Quarkus into the drama collection).
export OPENAI_API_KEY=$(grep '^OPENAI_API_KEY=' .env | cut -d= -f2-)
export SPRING_AI_VECTORSTORE_QDRANT_HOST=$(grep '^QDRANT_HOST=' .env | cut -d= -f2-)
export SPRING_AI_VECTORSTORE_QDRANT_API_KEY=$(grep '^QDRANT_API_KEY=' .env | cut -d= -f2-)
export SPRING_AI_VECTORSTORE_QDRANT_PORT=6334
export SPRING_AI_VECTORSTORE_QDRANT_USE_TLS=true

# Quarkus → devrag_oai_1536 (includes the config-reference tables → "default of quarkus.http.port" = 8080)
export SPRING_AI_VECTORSTORE_QDRANT_COLLECTION_NAME=devrag_oai_1536
java -jar backend/build/libs/backend.jar \
  --spring.profiles.active=localai,produce --spring.main.web-application-type=none \
  --ingest.corpus=quarkus 2>&1 | tee logs/ingest-quarkus-cloud.log

# Drama → devrag_drama_1536
export SPRING_AI_VECTORSTORE_QDRANT_COLLECTION_NAME=devrag_drama_1536
java -jar backend/build/libs/backend.jar \
  --spring.profiles.active=localai,produce --spring.main.web-application-type=none \
  --ingest.corpus=drama --ingest.drama.dir=data/folger 2>&1 | tee logs/ingest-drama-cloud.log
```

Ctrl-C after `Ingestion complete`. Citation URLs are read from each chunk's `source` at query time, so
a re-ingest goes live with **no serving redeploy**.

### Re-ingesting after a metadata-only change

The skip optimization keys on `content_hash` (chunk **text** only). A change that touches only
*metadata* — e.g. the per-line Folger `source` URL — is **skipped** on a plain re-ingest ("N skipped").
To apply it, **drop the collection first**, then re-ingest fresh:

```bash
QH=$(grep '^QDRANT_HOST=' .env | cut -d= -f2-); QK=$(grep '^QDRANT_API_KEY=' .env | cut -d= -f2-)
curl -s -X DELETE "https://$QH:6333/collections/devrag_drama_1536" -H "api-key: $QK"
#   … run the drama cloud re-ingest above …
```

**Filter payload indexes.** Cloud Qdrant runs in strict mode: a filtered query on an un-indexed field
is rejected (`INVALID_ARGUMENT: Index required`). The app auto-creates the `character`/`act`/`scene`/
`sensitivity` keyword indexes (`CorpusVectorStores.ensureFilterIndexes`, `wait=true`) the first time it
builds that corpus's store — so a **fresh deploy/restart recreates them automatically**. You only need
to recreate them by hand if you dropped the collection **while `devrag-api` was running and had already
cached that store** (the cached store won't re-run the creation). Either restart `devrag-api`, or:

```bash
for f in character act scene sensitivity; do
  curl -s -X PUT "https://$QH:6333/collections/devrag_drama_1536/index" -H "api-key: $QK" \
    -H "Content-Type: application/json" -d "{\"field_name\":\"$f\",\"field_schema\":\"keyword\"}"; echo
done
```

(Local Qdrant is non-strict — unindexed filtering still works, just slower, so this is cloud-only.)

### CORS (the UI origin)

A Cloud Run service answers at **two** URL formats — `<svc>-<hash>.a.run.app` and
`<svc>-<projectNumber>.<region>.run.app`. The browser sends whichever it loaded from as `Origin`, so
the API must allow **both** or the `/api/**` preflight returns `403`. `CORS_ALLOWED_ORIGIN` is a
comma-separated list (`CorsConfig` splits it); the deploy sets both. To adjust without a full redeploy:

```bash
gcloud run services update devrag-api --region=europe-west1 \
  --update-env-vars="^@^CORS_ALLOWED_ORIGIN=https://devrag-ui-nc3qcvjf2a-ew.a.run.app,https://devrag-ui-732061617886.europe-west1.run.app"
```
(`^@^` is gcloud's alternate delimiter, so the comma stays *inside* the value.)

### Smoke check after deploy

```bash
curl -s "$API/actuator/health"                               # UP
curl -s "$API/api/query" -H 'Content-Type: application/json' \
  -d '{"query":"How do I enable CORS in Quarkus?"}' | head   # grounded answer + citations
```
