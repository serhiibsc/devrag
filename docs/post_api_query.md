
```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant F as CorrelationIdFilter
    participant C as QueryController (api)
    participant RS as RagService (agent)
    participant CC as ChatClient
    participant RAA as RetrievalAugmentationAdvisor
    participant DR as DocumentRetriever adapter (agent.internal)
    participant RET as RetrievalService (retrieval iface)
    participant VS as QdrantVectorStore
    participant EM as EmbeddingModel (OpenAI)
    participant QD as Qdrant
    participant LLM as Anthropic Claude
    participant BOC as BeanOutputConverter (LlmRagAnswer)
    participant CH as CitationHydrator

    Client->>F: POST /api/query {query, topK?}
    F->>F: set MDC correlationId (X-Correlation-Id or gen)
    F->>C: forward
    C->>RS: answer(QueryRequest)
    RS->>RS: renderSystemPrompt(format) via String.replace
    RS->>CC: prompt + .advisors(ragAdvisor)
    CC->>RAA: advise(request)
    Note over RAA,DR: runs on ai-advisor-N pool<br>MDC kept via automatic context propagation
    RAA->>DR: retrieve(Query)
    DR->>RET: retrieve(query, topK, minScore)
    RET->>VS: similaritySearch(request)
    VS->>EM: embed(query) to 1536-dim vector
    EM-->>VS: query embedding
    VS->>QD: ANN search (cosine, topK)
    QD-->>VS: scored points
    VS-->>RET: List of Document
    RET-->>DR: List of RetrievedChunk
    DR-->>RAA: List of Document (mapped, invariant 8)
    RAA->>RAA: ContextualQueryAugmenter, documentFormatter prefixes numbered markers, allowEmptyContext true
    RAA->>LLM: augmented prompt (system + numbered context + question)
    LLM-->>RAA: JSON {answer, citedSourceIndices}
    RAA-->>CC: ChatResponse + metadata key rag_document_context
    CC-->>RS: ChatResponse
    RS->>BOC: convert(rawJson)
    BOC-->>RS: LlmRagAnswer {answer, citedSourceIndices}
    RS->>RS: read Documents from metadata DOCUMENT_CONTEXT
    RS->>CH: hydrate(indices, documents)
    CH->>CH: n maps to documents.get(n-1), drop out-of-range with WARN
    CH-->>RS: List of Citation
    RS-->>C: QueryResponse {answer, citations, metadata}
    C-->>Client: 200 JSON
```