# DevRAG

A Java/Spring **RAG service** that answers questions about [Quarkus](https://quarkus.io/) from its official AsciiDoc documentation — with a broad-vs-specific **query router**, **multi-hop retrieval**, and **source-aware synthesis** that returns answers with **server-hydrated citations**. Exposed as a streaming REST chat UI *and* as an **MCP server** (stdio + Streamable HTTP) consumable by Claude Desktop / Cursor / Claude.ai.

A solo portfolio project built to demonstrate **LLM integration** — retrieval grounding, an agentic retrieval pipeline, and production-grade transports — not just LLM usage. Deployed to GCP Cloud Run on an all-free-tier managed stack.

## Live demo

| | URL |
|---|---|
| 💬 Chat UI | **https://devrag-ui-nc3qcvjf2a-ew.a.run.app** |
| 🔌 API | `https://devrag-api-nc3qcvjf2a-ew.a.run.app` |
| 📖 OpenAPI / Swagger | `https://devrag-api-nc3qcvjf2a-ew.a.run.app/swagger-ui.html` |

> _Loom walkthrough: **TBD**_ · First request after idle is a cold start (~20–40s); then it's fast.

## Headline finding

> **Two OpenAI-shaped constants were masking a cheaper model that was fine all along.** The similarity threshold (`0.5`) and chunk size (`800` tokens) were both implicitly calibrated to OpenAI-1536. Re-tuning *both* per-model, the **free local stack** (Ollama all-minilm, 384d) came out **competitive-to-better** than OpenAI `text-embedding-3-small` (1536d):

| Embedding stack | Recall@10 | MRR | Cost |
|---|---|---|---|
| OpenAI text-embedding-3-small (1536d) | 0.848 | 0.739 | paid API |
| **Ollama all-minilm (384d, local)** | **0.913** | **0.816** | **free** |

The sharp part isn't "local wins" — it's that a *shared constant is a hidden coupling to one model*, and the failure mode is silent (empty result sets, dropped docs; no exception). Full write-up: [docs/findings.md](docs/findings.md) · numbers: [docs/experiments/](docs/experiments/results-2026-06-14.md).

## Architecture

```mermaid
graph TD
    subgraph Clients
        CD[Claude Desktop / Claude.ai]
        UI[React Chat UI]
    end

    subgraph devrag-api [Cloud Run: devrag-api]
        REST[REST /api/*]
        MCP[MCP server]
        AGT[Agent layer]
        RET[Retrieval]
        ING[Ingestion pipeline]
    end

    CD -->|stdio / Streamable HTTP| MCP
    UI -->|SSE + JSON| REST
    REST --> AGT
    MCP --> AGT
    AGT --> RET
    RET -->|vector search| QD[(Qdrant Cloud)]
    ING -->|embeddings| QD
    ING -->|produce| RP[(Redpanda Cloud)]
    RP -->|consume| ING
```

### Query flow

```mermaid
sequenceDiagram
    autonumber
    participant U as User (UI)
    participant API as devrag-api
    participant H as Haiku (router + decomposer)
    participant E as OpenAI embeddings
    participant Q as Qdrant Cloud
    participant S as Sonnet
    U->>API: POST /api/query/stream { query }
    API->>H: classify broad/specific + decompose into sub-queries
    API->>E: embed query / sub-queries
    E-->>API: vectors
    API->>Q: similarity search (router-resolved top-k)
    Q-->>API: chunks (RRF-fused across sub-queries)
    API->>S: synthesize answer grounded in chunks
    S-->>API: answer + 0-based cited source indices
    API->>API: hydrate Citations from retrieved chunks (server-side)
    API-->>U: SSE token stream + Sources footer
```

The LLM never returns URLs or metadata — it returns text plus 0-based source indices, and the server hydrates `Citation` records from the retrieved documents. Ingestion is a pluggable `CorpusSource` → chunker → embedding → `VectorStore.add()` pipeline (sync or async via Redpanda).

## Run locally

```bash
# Prerequisites: Docker, Java 25, Node 20+, OPENAI_API_KEY, ANTHROPIC_API_KEY
cp .env.example .env && $EDITOR .env
docker compose up -d          # Qdrant (+ Ollama + Redpanda + Redis in the local profile)
./gradlew :backend:bootRun --args='--spring.profiles.active=local'
curl http://localhost:8080/actuator/health
```

Frontend chat UI (Vite dev server on http://localhost:5173):

```bash
cd frontend && npm install && npm run dev
```

## Deployment

Two Cloud Run services in `europe-west1` (scale-to-zero free tier); keyless CI/CD via GitHub Actions
+ Workload Identity Federation — no service-account JSON keys in the repo.

- **`devrag-api`** — auto-deploys on push to `main` ([.github/workflows/deploy.yml](.github/workflows/deploy.yml)):
  a cached Gradle build produces the bootJar, then a runtime-only [Dockerfile](backend/Dockerfile)
  copies it in (plus an AppCDS archive for faster cold starts) — no Gradle inside Docker, so the
  image build is seconds, not minutes.
- **`devrag-ui`** — the React bundle on nginx, built/deployed manually
  ([deploy/cloudbuild-ui.yaml](deploy/cloudbuild-ui.yaml)); `VITE_API_BASE_URL` is baked in at build
  time and the API's `CORS_ALLOWED_ORIGIN` is set to the UI origin.

**Managed services (all free tier):** Qdrant Cloud (vectors, gRPC 6334 + TLS) and Redis Cloud
(durable chat memory + conversation metadata; requires RediSearch + RedisJSON). Redpanda is deferred —
the one-time corpus ingest runs in-process (`ingest.async=false`), so serving never needs Kafka.
Secrets live in Secret Manager and are injected as env vars (e.g. `redis-url` → `SPRING_DATA_REDIS_URL`).

**Cost protection** (the API is public + unauthenticated): a per-IP rate limit and a global, Redis-backed
daily quota return HTTP 429 (`app.security.public-api.*`), backed by a small `--max-instances` and
provider spend caps. First-time GCP bootstrap (Artifact Registry, runtime + deployer service
accounts, WIF pool) is scripted in [deploy/setup-gcp-cicd.sh](deploy/setup-gcp-cicd.sh).

```bash
git push origin main                                       # API → GitHub Actions builds + deploys
gcloud builds submit --config deploy/cloudbuild-ui.yaml .  # UI (when the frontend changes)
gcloud run deploy devrag-ui --region=europe-west1 \
  --image=europe-west1-docker.pkg.dev/$PROJECT/devrag/devrag-ui:v1
```

## Stack

| Layer | Tech |
|---|---|
| Runtime | Java 25, Spring Boot 4.1, Spring Framework 7 (virtual threads, no WebFlux) |
| AI | Spring AI 2.0, Anthropic Claude (Sonnet answers, Haiku routing) |
| Embeddings | OpenAI text-embedding-3-small (cloud) · Ollama all-minilm (local) |
| Vector store | Qdrant Cloud |
| Chat memory | Redis Cloud (durable, cloud profile) |
| Async pipeline | Redpanda Cloud (Kafka-compatible) |
| MCP | Spring AI MCP starters + bare `modelcontextprotocol/java-sdk` |
| Frontend | React + Vite (served by nginx on Cloud Run) |
| Deploy | GCP Cloud Run (2 services), Secret Manager, Artifact Registry; GitHub Actions + Workload Identity Federation |

## Code quality

```bash
./gradlew check          # compile, tests, Spotless (google-java-format AOSP), Checkstyle, NullAway
./gradlew spotlessApply  # auto-format Java sources (run before committing)
```
