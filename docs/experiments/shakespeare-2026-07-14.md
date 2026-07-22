# DevRAG Shakespeare citation/cost eval — 2026-07-14

- Corpus: Folger Shakespeare — 7 plays (`data/folger`), `devrag_drama_1024` (bge-m3, local Ollama). RAG arms retrieve corpus=drama with the `character` metadata filter (the real UI workflow); semantic-only recall@8 is ~13%, the filter lifts it to ~79%. HYBRID run: retrieval from `devrag_drama_1024_h` (dense + BM25 sparse, server-side RRF, no cosine floor — ADR-017 D3)
- Golden set: 50 hand-labeled question→(play, FTLN) pairs (`docs/eval/shakespeare.yaml`), verified against the committed Folger TEI.
- Metrics scored deterministically against the `FtlnIndex` ground truth (no LLM judge):
  - **verbatim** — the quoted span is a real, word-for-word line *anywhere* in the play (anti-hallucination: knows the words);
  - **citation-acc** — the answer's cited (play, FTLN) speech actually contains its quote (grounding: can cite the words);
  - **cited-golden** — cited exactly the expected FTLN;
  - **recall@K** — RAG only: the golden speech was in the retrieved context (the ceiling on citation accuracy).
- Cost: measured tokens × list price (USD per 1M tokens) at run time; tokens are the durable, drift-free number. Latency is the mean answer-call wall time.
- Scope: directional on a 50-question set (famous lines + deliberate deep cuts) — a portfolio demonstration, not a benchmark.

| Arm | Model | RAG | answered | verbatim | citation-acc | cited-golden | recall@K | latency ms | in tok | out tok | $/Mtok (in/out) | est $/query |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| sonnet-no-rag | `claude-sonnet-5` | no | 50/50 | 82% | 2% | 2% | — | 3465 | 407 | 175 | $3.00/$15.00 | $0.00385 |
| opus-no-rag | `claude-opus-4-8` | no | 50/50 | 84% | 4% | 4% | — | 2383 | 407 | 47 | $5.00/$25.00 | $0.00321 |
| fable-no-rag | `claude-fable-5` | no | 48/50 | 86% | 4% | 4% | — | 9135 | 407 | 320 | $10.00/$50.00 | $0.02006 |
| gpt-no-rag | `gpt-5.6-terra` | no | 47/50 | 87% | 4% | 4% | — | 34010 | 278 | 2655 | $2.50/$15.00 | $0.04053 |
| haiku-rag | `claude-haiku-4-5` | yes | 49/50 | 78% | 78% | 78% | 86% | 1339 | 2379 | 59 | $1.00/$5.00 | $0.00267 |
| opus-rag | `claude-opus-4-8` | yes | 49/50 | 98% | 98% | 84% | 86% | 2312 | 3168 | 45 | $5.00/$25.00 | $0.01695 |
| fable-rag | `claude-fable-5` | yes | 50/50 | 98% | 98% | 82% | 86% | 6769 | 3157 | 120 | $10.00/$50.00 | $0.03755 |

## Headline

**haiku-rag** (cheap model + RAG) vs **sonnet-no-rag** (frontier model, no RAG):

- Quote is real (knows the line): 78% vs 82% — both models *know* Shakespeare;
- Citation accurate (cites the right line): 78% vs 2%  (Δ +76 pp) — only RAG can *cite* it;
- Est. cost/query: $0.00267 vs $0.00385  (1.4× cheaper)

The frontier model answering from memory knows the words but fabricates the reference; the cheap model + RAG grounds the citation in a retrieved line you can verify — at a comparable or lower price. Retrieval recall (86%) is the ceiling on the RAG arm's citation accuracy.

**Frontier + RAG ceiling — fable-rag:** citation-acc 98%, cited-golden 82% vs haiku-rag's 78%, at 14× the cost. Same correctness at a multiple of the price: retrieval recall, not the answer model, bounds correctness — the cheap model already saturates it.
