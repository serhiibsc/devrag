# DevRAG

A Java 25 / Spring Boot 4 **RAG service** over two corpora — the [Quarkus](https://quarkus.io/) docs and the Folger Shakespeare plays — with a broad-vs-specific **query router**, **multi-hop retrieval**, **hybrid dense + BM25 retrieval** (Qdrant named vectors, server-side RRF fusion), a query-time **corpus router + metadata filter**, and source-aware synthesis returning **server-hydrated citations**. Served as a streaming REST chat UI *and* an **MCP server** (stdio + Streamable HTTP) for Claude Desktop / Cursor / Claude.ai. Deployed to GCP Cloud Run on an all-free-tier managed stack.

> _Loom walkthrough: **TBD**_

![DevRAG chat UI](docs/ui.png)

The REST API is documented with OpenAPI (Swagger UI); the same answer / corpus / metadata-filter surface is exposed as the MCP `answer_question` tool, and drama citations carry the Folger Through Line Number (`ftln`).

> **Corpus note:** the drama side is the Folger **primary text** (speeches, verbatim) plus a small set of short **editorial character/play blurbs** — a speeches-only corpus never *defines* its characters, so this gives grounded identity questions ("who is Othello?") something to cite.

## Aha moments

### 1 · A shared constant was a hidden coupling to one embedding model
Re-tuning the similarity threshold *and* chunk size **per model** (both were silently calibrated to OpenAI-1536), the **free local stack** matched or beat the paid one:

| Embedding | Recall@10 | MRR | Cost |
|---|---|---|---|
| OpenAI text-embedding-3-small (1536d) | 0.848 | 0.739 | paid |
| **Ollama all-minilm (384d, local)** | **0.913** | **0.816** | **free** |

The sharp part isn't "local wins" — it's that a shared constant is a hidden coupling to one model, and the failure mode is silent (empty result sets, no exception). → [eval writeup](docs/experiments/results-2026-06-10.md)

### 2 · Any model + RAG cites verifiable lines; no model can from memory
Multi-arm citation eval over Shakespeare — each cited line scored **deterministically** against the committed Folger text (`FtlnIndex`, no LLM judge). The table is produced by a committed **evaluation harness** — a one-command test rig that replays a hand-labeled golden set through every model-and-RAG arm and scores each cited line against the source text — so it's a reproducible measurement anyone can re-run, not a curated screenshot. The memory column goes up to the newest frontier models:

| Arm | citation-acc | cited-golden | quote-real | $/query |
|---|---|---|---|---|
| Sonnet 5, no RAG | 3% | 3% | 55% | $0.0032 |
| Opus 4.8, no RAG | **5%** | 5% | 82% | $0.0032 |
| **Haiku + RAG** | **74%** | 74% | 76% | $0.0017 |
| Opus 4.8 + RAG | **97%** | 76% | 100% | $0.0103 |

From memory, even the newest models know the *words* (Opus: 82% verbatim) and still fabricate the *reference* (≤5% citation accuracy) — grounding is not a model-size problem. Any model + retrieval flips it: Haiku hits 74% at $0.0017/query. The unlock is the **metadata filter** — semantic-only recall over Early-Modern verse is ~13%, filtering to the speaker lifts it to ~79%. And the sharp part: **Opus+RAG grounds 97% of its citations, yet its *correctness* (cited-golden 76%) sits at the retrieval-recall ceiling (79%)** — correctness is recall-bound, so you need better *retrieval*, not a bigger model. → [report](docs/experiments/shakespeare-2026-07-07.md)

That recall bound is now broken at the root: **hybrid retrieval** (ADR-017 D3) adds a BM25-style sparse vector next to the dense one — stateless `{tokenHash → termFreq}` from a pinned shared encoder, IDF applied *server-side* by Qdrant — and fuses both arms with **server-side RRF** in a single query. Measured: retrieval recall **79% → 89%**, and cited-golden **74% → 84%** (Haiku) / **76% → 87%** (Opus) — correctness moved while grounding stayed put, confirming it was recall-bound all along. The subtle part: hybrid *lost* to dense at k=8 (RRF's equal weighting lets the sparse arm dilute a strong dense head) and only wins from k=12 — so the flip ships with a hybrid retrieval-depth floor, not just a new index. And because RRF scores aren't cosine, the exact-quote queries the 0.5 floor silently emptied (`search_docs` returning `[]`) now come back. → [hybrid report](docs/experiments/hybrid-comparison-2026-07-08.md)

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

---

Shakespeare texts: [Folger Shakespeare](https://www.folgerdigitaltexts.org/), © Folger Shakespeare Library, [CC BY-NC 3.0](https://creativecommons.org/licenses/by-nc/3.0/) ([attribution](data/folger/ATTRIBUTION.md)). · Quality gate: `./gradlew check` (compile · tests · Spotless AOSP · Checkstyle · NullAway).
