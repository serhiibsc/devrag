# DevRAG

A Java/Spring RAG service that answers questions about [Quarkus](https://quarkus.io/) using its official AsciiDoc documentation as the knowledge corpus. Exposes both a REST API and an MCP server interface consumable by Claude Desktop, Cursor, and Claude.ai.

Built as 9-day interview material demonstrating deep integration (not just usage) of LLMs: multi-hop retrieval, query routing, source-aware synthesis with citations, and a production-grade MCP transport.

## Run locally

```bash
# Prerequisites: Docker, Java 25, Node 20+, OPENAI_API_KEY, ANTHROPIC_API_KEY
cp .env.example .env && $EDITOR .env
docker compose up -d          # starts Qdrant (+ Ollama + Redpanda in local profile)
./gradlew :backend:bootRun --args='--spring.profiles.active=local'
curl http://localhost:8080/actuator/health
```

Frontend chat UI (Vite dev server on http://localhost:5173, talks to the backend above):

```bash
cd frontend && npm install && npm run dev
```

## Code quality

```bash
./gradlew check          # compiles, runs tests, Spotless format check, Checkstyle
./gradlew spotlessApply  # auto-format all Java sources (run before committing)
```

Spotless enforces `google-java-format` AOSP style (4-space indent). If `check` fails with a Spotless error, run `spotlessApply` first.

## Deploy

> Deploy URL: _TBD_

## Demo

> Loom recording: _TBD_

## Architecture

```mermaid
graph TD
    subgraph Clients
        CD[Claude Desktop]
        UI[React Chat UI]
        CUR[Cursor]
    end

    subgraph devrag-api [Cloud Run: devrag-api]
        REST[REST /api/*]
        MCP[MCP server]
        AGT[Agent layer]
        RET[Retrieval]
        ING[Ingestion pipeline]
    end

    CD & CUR -->|stdio / Streamable HTTP| MCP
    UI -->|SSE + JSON| REST
    REST --> AGT
    MCP --> AGT
    AGT --> RET
    RET -->|vector search| QD[(Qdrant Cloud)]
    ING -->|embeddings| QD
    ING -->|produce| RP[(Redpanda Cloud)]
    RP -->|consume| ING
```

## Stack

| Layer | Tech |
|---|---|
| Runtime | Java 25, Spring Boot 4.0, Spring Framework 7 |
| AI | Spring AI 2.0, Anthropic Claude Sonnet |
| Embeddings | OpenAI text-embedding-3-small (primary), Ollama bge-small (local) |
| Vector store | Qdrant Cloud |
| Async pipeline | Redpanda Cloud (Kafka-compatible) |
| MCP | Spring AI MCP starters + bare modelcontextprotocol/java-sdk |
| Frontend | React + Vite (served by nginx on Cloud Run) |
| CI/CD | GitHub Actions → GCP Cloud Run |
