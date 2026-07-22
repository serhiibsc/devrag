# DevRAG

A Java 25 / Spring Boot 4 **RAG service** over two public corpora — the [Quarkus](https://quarkus.io/) docs and the Folger Shakespeare plays.

The retrieval path is agentic: a broad-vs-specific **query router**, **multi-hop** decomposition, **hybrid dense + BM25** retrieval (Qdrant named vectors, server-side RRF fusion), and a query-time **corpus router + metadata filter** — feeding source-aware synthesis that returns **server-hydrated citations**. Served as a streaming REST chat UI *and* an **MCP server** (stdio + Streamable HTTP) for Claude Desktop / Cursor / Claude.ai, on GCP Cloud Run over an all-free-tier managed stack.

> 🎥 **[Watch the demo walkthrough](https://vimeo.com/1210549285)** — ~6 min, Vimeo
>
> *Recorded before the cross-vendor DeepSeek arms were measured (2026-07-22), so the walkthrough's
> eval table shows the Anthropic + OpenAI arms only. The [current numbers](docs/experiments/shakespeare-2026-07-22.md)
> are in §2 below — the conclusion is unchanged, and DeepSeek strengthens it.*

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
Multi-arm citation eval over Shakespeare: each cited line is scored **deterministically** against the committed Folger text (`FtlnIndex`, no LLM judge). The **Folger Through Line Number** is what makes it checkable — every line carries one permanent id, so a citation either lands on the real text at that number or it doesn't. A committed **evaluation harness** replays a hand-labeled golden set through every model-and-RAG arm and scores each cited line against the source, so it's reproducible, not a screenshot. The memory column spans **three vendors** and a **120× price range**, up to each side's most capable model:

| Arm | citation-acc | cited-golden | verbatim | $/query |
|---|---|---|---|---|
| Sonnet 5, no RAG | 2% | 2% | 82% | $0.0038 |
| Opus 4.8, no RAG | 4% | 4% | 84% | $0.0032 |
| Fable 5, no RAG | 4% | 4% | 86% | $0.0201 |
| GPT‑5.6, no RAG | 4% | 4% | 87% | $0.0405 |
| DeepSeek v4-flash, no RAG | 4% | 4% | 82% | $0.0003 |
| **Haiku + RAG** | **78%** | **78%** | 78% | $0.0027 |
| Opus 4.8 + RAG | **98%** | 84% | 98% | $0.0170 |
| **Fable 5 + RAG** | **98%** | 82% | 98% | $0.0376 |
| **DeepSeek v4-flash + RAG** | **94%** | 82% | 94% | **$0.0005** |
| DeepSeek v4-pro + RAG | 88% | 84% | 88% | $0.0016 |

> 50-question set; rates are over answered questions. Memory arms answered 47–50/50 and RAG arms 49–50/50 (the GPT‑5.6 arm 47/50 — three calls lost to an OpenAI credit cap). All three vendors' most capable models (Fable 5, GPT‑5.6, DeepSeek v4-pro) teach the same lesson as the cheapest.

**How to read the columns** — each is a deterministic word-level match against the committed Folger text (`FtlnIndex`, no LLM judge; punctuation/case ignored):

- **citation-acc** (citation accuracy) — the speech at the **cited** `(play, FTLN)` actually contains the quoted line. This is *grounding*: did it cite a real line that says what it claims? Can exceed cited-golden — a model may cite a different-but-real speech it genuinely quoted.
- **cited-golden** — it cited the **exact expected** line (the golden FTLN). This is *correctness*, and it's bounded by retrieval recall — you can't cite a line you never retrieved.
- **verbatim** — the quoted line is word-for-word real: it appears **somewhere** in the play, cited correctly or not. This is *anti-hallucination* — does the model even know the words? A model answering from memory scores high here yet low on citation-acc (it knows the line, invents the reference). (A deterministic text match against the Folger corpus — no model decides this.)
- **$/query** — mean answer cost per question (each model's tokens at its vendor's list price).

From memory, even frontier models know the *words* (82–87% verbatim) yet fabricate the *reference* (≤4% citation accuracy) — across **every vendor, size and price point**: Anthropic's Sonnet, Opus and Fable, OpenAI's GPT‑5.6, and DeepSeek's v4-flash all invent the line number they cite, over a 120× spread in cost per query. Grounding is not a model-size, a vendor, or a budget problem.

Retrieval flips it — and **the cheapest model in the table flips it hardest**. DeepSeek v4-flash + RAG grounds **94%** of its citations at **$0.0005/query**: 5.6× cheaper than Haiku, and **78× cheaper than Fable 5 + RAG, which scores the identical cited-golden (82%)**. The expensive arms buy grounding polish (98% vs 94%), not correctness. Every RAG arm then converges on **82–84% cited-golden against an 86% retrieval ceiling**, whatever the vendor or price — the clearest possible statement that correctness is *recall-bound*, so the lever is better **retrieval**, not a bigger or pricier model. The point is reinforced *within* a single family: DeepSeek's pricier v4-pro costs 3.3× v4-flash and grounds **worse** (88% vs 94%). → [report](docs/experiments/shakespeare-2026-07-22.md)

> **DeepSeek is verbose, not slow.** Its per-answer wall-clock is higher (6.6 s vs Haiku's 1.3 s), but it emits **11× more output tokens** for the same three-field JSON answer (653 vs 59). Normalized, it is the *fastest* arm measured — ~10 ms per output token (~98 tok/s) against Haiku's ~23 ms (~44 tok/s) and Fable's ~56 ms. The open question is the verbosity itself: 653 tokens to return `{play, ftln, quote}` is ~11× what the task needs, and closing that gap would make it the latency winner too. (Derived from total non-streaming call time, so it bundles time-to-first-token — indicative, not a latency benchmark.)

That recall bound is broken at the root by **hybrid retrieval** (ADR-017 D3): a BM25-style sparse vector beside the dense one — stateless `{tokenHash → termFreq}` from a pinned shared encoder, IDF applied *server-side* by Qdrant — fused with **server-side RRF** in one query. On the original set it lifted retrieval recall **79% → 89%** and moved cited-golden with it (Haiku **74% → 84%**, Opus **76% → 87%**) while grounding held — confirming correctness was recall-bound all along (the harder 50-question set above sits at an 86% ceiling). The subtlety: hybrid *lost* to dense at k=8 (RRF's equal weighting lets the sparse arm dilute a strong dense head) and only wins from k=12 — so the flip ships with a retrieval-depth floor, not just a new index. And because RRF scores aren't cosine, the exact-quote queries the 0.5 floor silently emptied (`search_docs` returning `[]`) come back. → [hybrid report](docs/experiments/hybrid-comparison-2026-07-08.md)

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
