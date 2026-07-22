# DevRAG Shakespeare citation/cost eval — 2026-07-22 (cross-vendor: + DeepSeek)

- Corpus: Folger Shakespeare — 7 plays (`data/folger`), `devrag_drama_1024` (bge-m3, local Ollama). RAG arms retrieve corpus=drama with the `character` metadata filter (the real UI workflow); semantic-only recall@8 is ~13%, the filter lifts it to ~79%. HYBRID run: retrieval from `devrag_drama_1024_h` (dense + BM25 sparse, server-side RRF, no cosine floor — ADR-017 D3)
- Golden set: 50 hand-labeled question→(play, FTLN) pairs (`docs/eval/shakespeare.yaml`), verified against the committed Folger TEI.
- Metrics scored deterministically against the `FtlnIndex` ground truth (no LLM judge):
  - **verbatim** — the quoted span is a real, word-for-word line *anywhere* in the play (anti-hallucination: knows the words);
  - **citation-acc** — the answer's cited (play, FTLN) speech actually contains its quote (grounding: can cite the words);
  - **cited-golden** — cited exactly the expected FTLN;
  - **recall@K** — RAG only: the golden speech was in the retrieved context (the ceiling on citation accuracy).
- Cost: measured tokens × list price (USD per 1M tokens) at run time; tokens are the durable, drift-free number. Latency is the mean answer-call wall time.
- Scope: directional on a 50-question set (famous lines + deliberate deep cuts) — a portfolio demonstration, not a benchmark.

> **Provenance — this table is assembled, not from one run.** The three DeepSeek rows were measured
> on 2026-07-22; the Anthropic/OpenAI rows are carried over verbatim from
> [`shakespeare-2026-07-14.md`](shakespeare-2026-07-14.md). Both runs used the **same** golden set,
> retrieval pipeline, `character` filter and hybrid mode, so the rows are directly comparable — only
> the answer model differs. Re-running the Anthropic/OpenAI arms would cost ~$6 to reproduce numbers
> that did not change, so they were not re-billed.

| Arm | Model | RAG | answered | verbatim | citation-acc | cited-golden | recall@K | latency ms | in tok | out tok | $/Mtok (in/out) | est $/query |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| sonnet-no-rag | `claude-sonnet-5` | no | 50/50 | 82% | 2% | 2% | — | 3465 | 407 | 175 | $3.00/$15.00 | $0.00385 |
| opus-no-rag | `claude-opus-4-8` | no | 50/50 | 84% | 4% | 4% | — | 2383 | 407 | 47 | $5.00/$25.00 | $0.00321 |
| fable-no-rag | `claude-fable-5` | no | 48/50 | 86% | 4% | 4% | — | 9135 | 407 | 320 | $10.00/$50.00 | $0.02006 |
| gpt-no-rag | `gpt-5.6-terra` | no | 47/50 | 87% | 4% | 4% | — | 34010 | 278 | 2655 | $2.50/$15.00 | $0.04053 |
| deepseek-no-rag | `deepseek-v4-flash` | no | 50/50 | 82% | 4% | 4% | — | 11911 | 274 | 1066 | $0.14/$0.28 | $0.00034 |
| haiku-rag | `claude-haiku-4-5` | yes | 49/50 | 78% | 78% | 78% | 86% | 1339 | 2379 | 59 | $1.00/$5.00 | $0.00267 |
| opus-rag | `claude-opus-4-8` | yes | 49/50 | 98% | 98% | 84% | 86% | 2312 | 3168 | 45 | $5.00/$25.00 | $0.01695 |
| fable-rag | `claude-fable-5` | yes | 50/50 | 98% | 98% | 82% | 86% | 6769 | 3157 | 120 | $10.00/$50.00 | $0.03755 |
| **deepseek-rag** | `deepseek-v4-flash` | yes | 50/50 | 94% | **94%** | 82% | 86% | 6648 | 2132 | 653 | $0.14/$0.28 | **$0.00048** |
| deepseek-pro-rag | `deepseek-v4-pro` | yes | 49/50 | 88% | 88% | 84% | 88% | 11374 | 2116 | 776 | $0.44/$0.87 | $0.00160 |

## Headline

**Fabrication is a property of answering from memory, not of any vendor, size or price point.** Five
memory arms across **three vendors** — Anthropic (Sonnet 5, Opus 4.8, Fable 5), OpenAI (GPT-5.6) and
DeepSeek (v4-flash) — spanning a **120× price range** ($0.00034 → $0.04053/query) all land at
**2–4% citation accuracy**, while knowing the words perfectly well (82–87% verbatim). Every one of
them invents the line number. This is the "weak baseline" objection closed: it is not that we picked
a small model.

**Retrieval flips it, and the cheapest model in the table flips it hardest.** `deepseek-rag`
(v4-flash) grounds **94%** of its citations at **$0.00048/query** — 5.6× cheaper than Haiku, and
**78× cheaper than `fable-rag`, which scores the identical cited-golden (82%)**. Correctness costs
nothing here; the expensive arms buy grounding polish (98% vs 94%), not correctness.

**Correctness is recall-bound — now shown cross-vendor.** Every RAG arm converges on 82–84%
cited-golden against an 86–88% retrieval ceiling, regardless of vendor or price. That the same
ceiling binds Anthropic, and DeepSeek independently, is the strongest form of the claim: the lever is
retrieval, not the answer model.

**A pricier tier inside the same family buys nothing — replicated.** `deepseek-pro-rag` costs 3.3×
`deepseek-rag` and scores *lower* grounding (88% vs 94%); its cited-golden edge (84% vs 82%) is a
single question, i.e. noise. This reproduces the Anthropic result (Opus/Fable over Haiku) **inside
DeepSeek's own model family**, which makes it much harder to read as a vendor artifact.

**DeepSeek is verbose, not slow.** Raw per-answer wall-clock (6.6–11.9 s vs Haiku's 1.3 s) is *not* a
like-for-like latency comparison — the arms emit wildly different amounts of output, so normalizing
by output tokens is the only defensible reading. Normalized, DeepSeek is the **fastest** generation
in the table:

| Arm | latency ms | out tok | ms / out tok | ~tok/s |
|---|---:|---:|---:|---:|
| deepseek-rag | 6648 | 653 | **10.2** | **98** |
| deepseek-no-rag | 11911 | 1066 | 11.2 | 89 |
| gpt-no-rag | 34010 | 2655 | 12.8 | 78 |
| deepseek-pro-rag | 11374 | 776 | 14.7 | 68 |
| sonnet-no-rag | 3465 | 175 | 19.8 | 51 |
| haiku-rag | 1339 | 59 | 22.7 | 44 |
| fable-no-rag | 9135 | 320 | 28.5 | 35 |
| opus-no-rag | 2383 | 47 | 50.7 | 20 |
| opus-rag | 2312 | 45 | 51.4 | 19 |
| fable-rag | 6769 | 120 | 56.4 | 18 |

The real finding is **verbosity, not speed**: `deepseek-rag` spends 653 output tokens returning a
three-field `{play, ftln, quote}` object that Haiku returns in 59 — ~11× more than the task needs. At
its measured ~98 tok/s a 59-token answer would complete in ~600 ms, i.e. *faster* than Haiku. The
lever here is prompt/verbosity tuning, not the model.

⚠️ Treat the ms/token column as indicative, not a benchmark: these are total **non-streaming** call
times, so each bundles a fixed time-to-first-token and network round-trip the harness never isolated
— and a fixed overhead inflates the short-output arms (Haiku, Opus) more than the long ones.
Measuring latency properly needs a dedicated streaming probe (TTFT + steady-state tok/s), which is
out of scope for a citation/cost eval.

Do not over-read `deepseek-pro-rag`'s recall@K (88% vs 86%): that is one question. Retrieval is
identical across arms, but the planner's Haiku classify/decompose is a live LLM call, so depth varies
slightly between runs.
