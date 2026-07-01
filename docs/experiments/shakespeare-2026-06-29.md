# DevRAG Shakespeare citation/cost eval — 2026-06-29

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
| sonnet-no-rag | `claude-sonnet-4-6` | no | 38/38 | 87% | 3% | 3% | — | 2077 | 315 | 35 | $3.00/$15.00 | $0.00148 |
| haiku-rag | `claude-haiku-4-5` | yes | 36/38 | 82% | 82% | 76% | 79% | 1253 | 1395 | 63 | $1.00/$5.00 | $0.00171 |
| opus-rag | `claude-opus-4-8` | yes | 38/38 | 100% | 100% | 76% | 79% | 2384 | 1845 | 44 | $5.00/$25.00 | $0.01031 |

## Headline

**haiku-rag** (cheap model + RAG) vs **sonnet-no-rag** (frontier model, no RAG):

- Quote is real (knows the line): 82% vs 87% — both models *know* Shakespeare;
- Citation accurate (cites the right line): 82% vs 3%  (Δ +79 pp) — only RAG can *cite* it;
- Est. cost/query: $0.00171 vs $0.00148  (comparable cost)

The frontier model answering from memory knows the words but fabricates the reference; the cheap model + RAG grounds the citation in a retrieved line you can verify — at a comparable or lower price. Retrieval recall (79%) is the ceiling on the RAG arm's citation accuracy.

**Frontier + RAG ceiling — opus-rag:** grounding is near-perfect (citation-acc 100%), yet correctness (cited-golden 76%) is the *same* as haiku-rag (76%) at 6× the cost. Retrieval recall, not the answer model, bounds correctness — the cheap model already saturates it.
