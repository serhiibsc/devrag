# DevRAG Shakespeare citation/cost eval — 2026-07-08

- Corpus: Folger Shakespeare — 7 plays (`data/folger`), `devrag_drama_1024` (bge-m3, local Ollama). RAG arms retrieve corpus=drama with the `character` metadata filter (the real UI workflow); semantic-only recall@8 is ~13%, the filter lifts it to ~79%. HYBRID run: retrieval from `devrag_drama_1024_h` (dense + BM25 sparse, server-side RRF, no cosine floor — ADR-017 D3)
- Golden set: 38 hand-labeled question→(play, FTLN) pairs (`docs/eval/shakespeare.yaml`), verified against the committed Folger TEI.
- Metrics scored deterministically against the `FtlnIndex` ground truth (no LLM judge):
  - **quote-real** — the quoted span is a real verbatim line *anywhere* in the play (anti-hallucination: knows the words);
  - **citation-acc** — the answer's cited (play, FTLN) speech actually contains its quote (grounding: can cite the words);
  - **cited-golden** — cited exactly the expected FTLN;
  - **recall@K** — RAG only: the golden speech was in the retrieved context (the ceiling on citation accuracy).
- Cost: measured tokens × list price (USD per 1M tokens) at run time; tokens are the durable, drift-free number. Latency is the mean answer-call wall time.
- Scope: directional on a 38-question, deliberately famous-line-skewed set — a portfolio demonstration, not a benchmark.

| Arm | Model | RAG | answered | quote-real | citation-acc | cited-golden | recall@K | latency ms | in tok | out tok | $/Mtok (in/out) | est $/query |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| sonnet-no-rag | `claude-sonnet-5` | no | 26/38 | 63% | 3% | 3% | — | 2888 | 404 | 131 | $3.00/$15.00 | $0.00318 |
| opus-no-rag | `claude-opus-4-8` | no | 37/38 | 74% | 8% | 8% | — | 2315 | 404 | 48 | $5.00/$25.00 | $0.00321 |
| fable-no-rag | `claude-fable-5` | no | 0/38 | 0% | 0% | 0% | — | 8188 | 404 | 291 | $10.00/$50.00 | $0.01859 |
| haiku-rag | `claude-haiku-4-5` | yes | 37/38 | 76% | 76% | 84% | 89% | 1432 | 2361 | 68 | $1.00/$5.00 | $0.00270 |
| opus-rag | `claude-opus-4-8` | yes | 37/38 | 97% | 97% | 87% | 89% | 1993 | 3113 | 43 | $5.00/$25.00 | $0.01664 |
| fable-rag | `claude-fable-5` | yes | 17/38 | 45% | 45% | 42% | 89% | 6595 | 3111 | 114 | $10.00/$50.00 | $0.03679 |

## Headline

**haiku-rag** (cheap model + RAG) vs **sonnet-no-rag** (frontier model, no RAG):

- Quote is real (knows the line): 76% vs 63% — both models *know* Shakespeare;
- Citation accurate (cites the right line): 76% vs 3%  (Δ +74 pp) — only RAG can *cite* it;
- Est. cost/query: $0.00270 vs $0.00318  (1.2× cheaper)

The frontier model answering from memory knows the words but fabricates the reference; the cheap model + RAG grounds the citation in a retrieved line you can verify — at a comparable or lower price. Retrieval recall (89%) is the ceiling on the RAG arm's citation accuracy.

**Frontier + RAG ceiling — fable-rag:** citation-acc 45%, cited-golden 42% vs haiku-rag's 84%, at 14× the cost. ⚠ This arm answered 17/38 — the misses are usually output-parsing failures, not capability; fix the harness and re-run before reading this row.
