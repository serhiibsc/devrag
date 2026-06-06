# Notes 

> Markdown whiteboard. Tags: TODO, REVIEW, IDEA.
> Rule: delete a TODO the moment it is done. Add to git commit message instead.

=====================================================================

## Keyword bank — Now (Days 1–4)

| Concept | Search keywords | Anchor |
|---|---|---|
| Embeddings | dense vector embedding, semantic similarity, cosine similarity, query vs passage embedding (asymmetric), embedding dimensions | SBERT paper (Reimers & Gurevych 2019, arxiv 1908.10084) |
| Vector search | approximate nearest neighbor (ANN), HNSW graph, recall vs latency, distance metric (cosine/dot/L2), `top-k`, similarity threshold | HNSW paper (arxiv 1603.09320); Qdrant concepts docs |
| What we ingest / why | document chunking, fixed-size vs semantic chunking, chunk overlap, token-based splitting, metadata enrichment | "chunking strategies RAG" (Pinecone/LangChain guides) |
| What we augment | retrieval-augmented generation, context window injection, grounding, in-context learning, prompt stuffing | RAG paper (Lewis et al. 2020, arxiv 2005.11401) |
| Citations / anti-hallucination | structured output, JSON mode / constrained decoding, server-side grounding, source attribution, index-based citation | Anthropic tool-use / structured output docs |
| Spring AI advisor | `ChatClient`, advisor chain, `RetrievalAugmentationAdvisor`, `QueryAugmenter`, `DocumentRetriever`, `BeanOutputConverter` | docs.spring.io/spring-ai/reference (ChatClient + Advisors, RAG) |
| Anthropic/OpenAI APIs | chat completions, system prompt, embeddings endpoint, `text-embedding-3-small`, model context window, token cost | OpenAI embeddings guide; Anthropic Messages API docs |
| MCP (Day 4) | Model Context Protocol, JSON-RPC over stdio, Streamable HTTP transport, tool schema (JSON Schema), `_meta`, MCP host vs server | modelcontextprotocol.io spec |
| Modulith | hexagonal/ports-and-adapters, named interface, bounded context, `@ApplicationModule` | docs.spring.io/spring-modulith |

app.rag.similarity-threshold:0.5

Embeddings and cosine similarity — how text becomes vectors and why “close” vectors mean similar meaning. cosinesimilarity or Manhatten / Euclidean distance, semantically similar sentences can be found

Autoregressive decoding — how the model predicts one token at a time using previous tokens as context.

Softmax + temperature + top-k/top-p — how the next token is selected from logits.

HNSW paper §1–2 only → ANN intuition, skip the math - HNSW — Malkov & Yashunin 2016 - https://arxiv.org/abs/1603.09320

Qdrant concepts (vectors, search, indexing)	https://qdrant.tech/documentation/concepts/
Pinecone chunking strategies	https://www.pinecone.io/learn/chunking-strategies/
LangChain text splitters (chunking)	https://python.langchain.com/docs/concepts/text_splitters/

1. Visual intuition first (watch)
3Blue1Brown — "Visualizing Attention, a Transformer's Heart" → https://www.youtube.com/watch?v=wjZofJX0v4M — best visual explanation of how words become vectors and why direction = meaning

Transformer Explainer (interactive) → https://poloclub.github.io/transformer-explainer/ — play with a live transformer, see attention scores update in real time

2. Embeddings + cosine similarity (read)
NLP Illustrated Part 2 — Word Embeddings (Towards Data Science) → https://towardsdatascience.com/nlp-illustrated-part-2-word-embeddings-6d718ac40b7d/ — illustrated, beginner-friendly

Cosine Similarity and Text Embeddings in Python (Earthly) → https://earthly.dev/blog/cosine_similarity_text_embeddings/ — hands-on Python examples, ties theory to code

Why cosine over Euclidean/Manhattan (Reddit ML thread) → https://www.reddit.com/r/learnmachinelearning/comments/12cp2cg/ — short, dense, practical

3. Sentence embeddings (read + run code)
SBERT official STS docs → https://sbert.net/docs/sentence_transformer/usage/semantic_textual_similarity.html — 20-line runnable example, shows cosine/dot/Manhattan/Euclidean comparison side by side

Reciprocal Rank Fusion — the canonical 2009 Cormack paper is short; the Wikipedia summary is enough. https://en.wikipedia.org/wiki/Reciprocal_rank_fusion
Spring AI 2.0 DocumentRetriever interface contract — confirm retrieve(Query) signature in M8 docs; a wrapper retriever is just another implementation. https://docs.spring.io/spring-ai/reference/api/retrieval-augmentation-advisor.html
Executors.newVirtualThreadPerTaskExecutor() lifecycle — should the executor be per-request (cheap, no shutdown ceremony needed) or a singleton bean? For 2–4 tasks per request, per-request is fine; for higher fan-out, a shared bean avoids excessive thread-builder overhead.

RRF original paper (Cormack 2009) — 4 pages, gives you k=60 rationale and the corner cases: https://plg.uwaterloo.ca/~gvcormack/cormacksigir09-rrf.pdf
Spring AI 2.0-M8 Query context propagation — confirm Query.context() is populated from ChatClientRequest.context() in the M8 source. The wrapper retriever depends on it.
Executors.newVirtualThreadPerTaskExecutor() reuse — VTs are not pooled but the executor is; safe to declare singleton.

Spring AI chat-memory repositories + Redis props/TTL: https://docs.spring.io/spring-ai/reference/api/chat-memory.html
TestContainers Redis module (com.redis:testcontainers-redis or GenericContainer("redis")): https://java.testcontainers.org/modules/databases/



Spring SseEmitter lifecycle in servlet stack — onCompletion, onTimeout, onError hooks; the gotcha is that an unhandled exception during send() doesn't auto-complete the emitter. https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-async.html#mvc-ann-async-sse
Reactor Flux subscription vs block() — Flux returned by ChatClient.stream() is cold; subscribe explicitly inside the controller method; do NOT call .block() (would freeze the request thread).
EventSource API constraints — GET-only by default, no custom headers. Workarounds: use fetch with ReadableStream for POST+SSE, or pass auth/session via cookie/query-string. Since session is X-Session-Id, this is the one thing that breaks if you use plain EventSource. Decide D7.3 carefully: X-Session-Id header conflicts with EventSource. Either switch to query-string ?sessionId=..., or use fetch + ReadableStream on the frontend. Worth a small ADR amendment.

================== DONE ======================

- https://docs.spring.io/spring-ai/reference/2.0/concepts.html
- RAG paper abstract + intro (15 min) → https://arxiv.org/abs/2005.11401
- SBERT abstract + §3 (20 min) https://arxiv.org/abs/1908.10084




