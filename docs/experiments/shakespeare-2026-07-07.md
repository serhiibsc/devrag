# DevRAG Shakespeare citation/cost eval — 2026-07-07

- Corpus: Folger Shakespeare — 7 plays (`data/folger`), `devrag_drama_1024` (bge-m3, local Ollama). RAG arms retrieve corpus=drama with the `character` metadata filter (the real UI workflow); semantic-only recall@8 is ~13%, the filter lifts it to ~79%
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
| sonnet-no-rag | `claude-sonnet-5` | no | 23/38 | 55% | 3% | 3% | — | 3327 | 404 | 134 | $3.00/$15.00 | $0.00322 |
| opus-no-rag | `claude-opus-4-8` | no | 38/38 | 82% | 5% | 5% | — | 2277 | 404 | 48 | $5.00/$25.00 | $0.00321 |
| fable-no-rag | `claude-fable-5` | no | 0/38 | 0% | 0% | 0% | — | 10924 | 404 | 320 | $10.00/$50.00 | $0.02006 |
| haiku-rag | `claude-haiku-4-5` | yes | 34/38 | 76% | 74% | 74% | 76% | 1228 | 1386 | 65 | $1.00/$5.00 | $0.00171 |
| opus-rag | `claude-opus-4-8` | yes | 38/38 | 100% | 97% | 76% | 79% | 2540 | 1838 | 44 | $5.00/$25.00 | $0.01029 |
| fable-rag | `claude-fable-5` | yes | 15/38 | 39% | 39% | 39% | 79% | 6352 | 1848 | 128 | $10.00/$50.00 | $0.02490 |

## Headline

**haiku-rag** (cheap model + RAG) vs **sonnet-no-rag** (frontier model, no RAG):

- Quote is real (knows the line): 76% vs 55% — both models *know* Shakespeare;
- Citation accurate (cites the right line): 74% vs 3%  (Δ +71 pp) — only RAG can *cite* it;
- Est. cost/query: $0.00171 vs $0.00322  (1.9× cheaper)

The frontier model answering from memory knows the words but fabricates the reference; the cheap model + RAG grounds the citation in a retrieved line you can verify — at a comparable or lower price. Retrieval recall (76%) is the ceiling on the RAG arm's citation accuracy.

**Frontier + RAG ceiling — fable-rag:** citation-acc 39%, cited-golden 39% vs haiku-rag's 74%, at 15× the cost. ⚠ This arm answered 15/38 — the misses are usually output-parsing failures, not capability; fix the harness and re-run before reading this row.
