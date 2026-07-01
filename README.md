# DevRAG

A Java 25 / Spring Boot 4 **RAG service** over two corpora — the [Quarkus](https://quarkus.io/) docs and the Folger Shakespeare plays — with a broad-vs-specific **query router**, **multi-hop retrieval**, a query-time **corpus router + metadata filter**, and source-aware synthesis returning **server-hydrated citations**. Served as a streaming REST chat UI *and* an **MCP server** (stdio + Streamable HTTP) for Claude Desktop / Cursor / Claude.ai.

Solo portfolio project — built to prove LLM **integration** (retrieval grounding, an agentic pipeline, production transports), not LLM usage. Deployed to GCP Cloud Run on an all-free-tier managed stack.

## Live demo

| | |
|---|---|
| 💬 Chat UI | **https://devrag-ui-nc3qcvjf2a-ew.a.run.app** |
| 🔌 API | `https://devrag-api-nc3qcvjf2a-ew.a.run.app` |
| 📖 OpenAPI | `https://devrag-api-nc3qcvjf2a-ew.a.run.app/swagger-ui.html` |

> _Loom walkthrough: **TBD**_ · the first request after idle is a ~20–40s cold start, then fast.

**Try the multi-corpus pipeline** — pick a corpus in the UI (for drama, an optional speaker filter narrows retrieval):

| Ask | Corpus | What it shows |
|---|---|---|
| _"How do I enable CORS in Quarkus?"_ | Quarkus | the docs corpus |
| _"What does Hamlet say about death?"_ + speaker `HAMLET` | Shakespeare | second corpus + the `character` metadata filter |
| _"What's the famous dagger line in Macbeth?"_ | Auto | the Haiku **corpus router** picks `drama` for you |

```bash
curl -s "$API/api/query" -H 'Content-Type: application/json' \
  -d '{ "query": "What does Hamlet say about death?", "corpus": "drama", "filter": { "character": "HAMLET" } }'
```
`corpus` ∈ `quarkus` (default) · `drama` · `auto`; the same args are exposed on the MCP `answer_question` tool, and drama citations carry the Folger Through Line Number (`ftln`).

## Two findings — the proof it's integration, not usage

### 1 · A shared constant was a hidden coupling to one embedding model
Re-tuning the similarity threshold *and* chunk size **per model** (both were silently calibrated to OpenAI-1536), the **free local stack** matched or beat the paid one:

| Embedding | Recall@10 | MRR | Cost |
|---|---|---|---|
| OpenAI text-embedding-3-small (1536d) | 0.848 | 0.739 | paid |
| **Ollama all-minilm (384d, local)** | **0.913** | **0.816** | **free** |

The sharp part isn't "local wins" — it's that a shared constant is a hidden coupling to one model, and the failure mode is silent (empty result sets, no exception). → [eval writeup](docs/experiments/results-2026-06-10.md)

### 2 · A cheap model + RAG cites verifiable lines; a frontier model fabricates them
Three-arm citation eval over Shakespeare — each cited line scored **deterministically** against the committed Folger text (`FtlnIndex`, no LLM judge):

| Arm | citation-acc | cited-golden | quote-real | $/query |
|---|---|---|---|---|
| Sonnet, no RAG | **3%** | 3% | 87% | $0.0015 |
| **Haiku + RAG** | **82%** | 76% | 82% | $0.0017 |
| Opus + RAG | 100% | 76% | 100% | $0.0103 |

Both models *know* the lines (quote-real ~85%); only RAG can *cite* them (82% vs 3%, Δ +79pp), at comparable cost. The unlock is the **metadata filter** — semantic-only recall over Early-Modern verse is ~13%, filtering to the speaker lifts it to ~79%. And the sharp part: **Opus+RAG never fabricates (100%) but its *correctness* (cited-golden 76%) equals Haiku's at 6× the cost** — correctness is recall-bound, so you need better *retrieval* (hybrid BM25 is the next lever), not a bigger model. → [report](docs/experiments/shakespeare-2026-06-29.md)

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
        AGT["Agent — corpus router · query router · multi-hop"]
        RET["Retrieval — VectorStore owner + metadata filter"]
        ING[Ingestion: pluggable CorpusSource]
    end
    CD -->|stdio / Streamable HTTP| MCP
    UI -->|SSE + JSON| REST
    REST --> AGT
    MCP --> AGT
    AGT --> RET
    RET -->|vector search| QD[(Qdrant)]
    ING -->|embeddings| QD
```

The LLM never returns URLs — it returns text plus 0-based source indices, and the server hydrates `Citation`s from the retrieved chunks. Ingestion is a pluggable `CorpusSource` → chunk → embed → `VectorStore.add()` pipeline. Module boundaries, the advisor-context seam, transports, and the metadata schema are in the design deep-dive.

**Docs:** [design deep-dive + invariants](docs/DESIGN.md) · [architecture decisions (ADRs)](docs/adr/) · [eval methodology](docs/experiments/) · [runbook (dev + deploy)](docs/RUNBOOK.md) · [roadmap](docs/ROADMAP.md)

## Run locally

```bash
# Prerequisites: Docker, Java 25, Node 20+, OPENAI_API_KEY, ANTHROPIC_API_KEY
cp .env.example .env && $EDITOR .env
docker compose up -d                                          # Qdrant (+ Ollama + Redpanda + Redis)
./gradlew :backend:bootRun --args='--spring.profiles.active=local'
cd frontend && npm install && npm run dev                     # UI on http://localhost:5173
```

## Deploy

Two scale-to-zero Cloud Run services in `europe-west1`, **keyless CI/CD** (GitHub Actions + Workload Identity Federation — no SA-key JSON in the repo). `git push origin main` builds the bootJar (cached Gradle, outside Docker) and deploys `devrag-api`; the UI deploys via `deploy/cloudbuild-ui.yaml`. All-free-tier managed services (Qdrant Cloud, Redis Cloud), secrets in Secret Manager, per-IP + global rate limits on the public API. → runbook: [docs/RUNBOOK.md](docs/RUNBOOK.md)

## Stack

| Layer | Tech |
|---|---|
| Runtime | Java 25, Spring Boot 4.1, Spring Modulith (virtual threads, no WebFlux) |
| AI | Spring AI 2.0, Anthropic Claude (Sonnet answers · Haiku routing) |
| Embeddings | OpenAI text-embedding-3-small (cloud) · Ollama bge-m3 / all-minilm (local) |
| Data | Qdrant (vectors) · Redis Cloud (chat memory) · Redpanda (async ingest) |
| MCP | Spring AI MCP starters + bare `modelcontextprotocol/java-sdk` |
| Frontend · Deploy | React + Vite · GCP Cloud Run + Secret Manager + GitHub Actions/WIF |

The bet: as models commoditize, the durable value is *how you connect them to data* — grounded, federated (MCP), attributable, cheap. The code is shaped for that.

---

Shakespeare texts: [Folger Shakespeare](https://www.folgerdigitaltexts.org/), © Folger Shakespeare Library, [CC BY-NC 3.0](https://creativecommons.org/licenses/by-nc/3.0/) ([attribution](data/folger/ATTRIBUTION.md)). · Quality gate: `./gradlew check` (compile · tests · Spotless AOSP · Checkstyle · NullAway).
