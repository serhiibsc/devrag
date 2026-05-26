# DevRAG — 9-Day Plan

| Day | Milestone | Definition of done | Status |
|---|---|---|---|
| 1 | Foundations | `docker-compose up` starts app + Qdrant; `/actuator/health` green; Modulith module stubs verified; ADRs 001-006 committed; CLAUDE.md + README skeleton live | [x] |
| 2 | Async ingestion pipeline | Quarkus shallow clone @ `3.36.0` → asciidoctorj parse → corpus filter → `TokenTextSplitter(800/100)` → Redpanda `quarkus.docs.chunks` → consume with retry+DLT → embed (Qdrant pre-check, Resilience4j) → `VectorStore.add()`; safety hatch `ingest.async=false` for in-process run; profiles: `produce`, `consume`, `ingest` | [x] |
| 3 | Baseline RAG | `ChatClient` + RAA + `BeanOutputConverter<LlmRagAnswer>`; server-side citation hydration; correlation ID across HTTP+Kafka+Reactor threads; named-interface `RetrievalService` in `retrieval`, adapter in `agent`; verification playbook + DESIGN.md "RAG patterns considered". Closed with RAA refactor + Hooks.enableAutomaticContextPropagation() for MDC across `ai-advisor-N`; ADR-011 added. | [x] |
| 4 | MCP server | `search_docs` + `answer_question` exposed via `spring-ai-starter-mcp-server` (stdio profile); Claude Desktop config snippet in `docs/mcp/`; one tool also wired via bare java-sdk for ADR-005 | [ ] |
| 5 | Query router | Classifier (small LLM call) labels query broad vs specific; routes to wide-k vs narrow-k retrieval; routing decision visible in MDC/logs | [ ] |
| 6 | Multi-hop retrieval | Query decomposition (LLM call) → N sub-queries → parallel retrieval → fusion (RRF or dedupe by chunk id) → synthesis with combined sources | [ ] |
| 7 | Streaming + React UI | SseEmitter streams tokens; Vite chat UI consumes SSE; citations rendered inline; CORS configured | [ ] |
| 8 | Polish | I8: Micrometer counters at each ingestion stage; I9: Qdrant `HealthIndicator` wired to `/actuator/health`; Springdoc OpenAPI customisation; structured JSON logging in prod profile; TestContainers integration test (Qdrant + Kafka); `@ModuleTest` per module verified; GitHub Actions CI green (build + test + docker) | [ ] |
| 9 | Deploy + demo | Two Cloud Run services deployed; env wired via Secret Manager; README with Mermaid arch + sequence diagrams; 90-sec Loom recorded; demo URL in README | [ ] |
