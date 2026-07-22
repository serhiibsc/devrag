# DevRAG hybrid retrieval (dense + BM25) — dense-vs-hybrid comparison — 2026-07-08

**Status: local dense-vs-hybrid recall MEASURED (2026-07-08, valid run — hybrid pass verified: 38
`Retrieving hybrid` calls against `_h`). Headline: hybrid trades head precision for tail recall —
worse @8 (71% vs 79%), decisively better @12+ (89% vs 79%) — so `app.rag.hybrid.min-top-k: 12`
ships with the flip. Remaining: hybrid citation-arm re-run, cloud rollout.**

## Ingest parity (local, 2026-07-08)

`devrag_drama_1024_h` ingested with `--ingest.hybrid.enabled=true`: **6761 docs → 6708 chunks
dispatched, 0 skipped; `points_count` = 6708 — exact parity with the dense `devrag_drama_1024`.**
Same deterministic point ids, full payload, dense + sparse named vectors per point.

**Cloud (2026-07-08): `devrag_drama_1536_h` ingested (OpenAI 1536d) — 6761 docs → 6705 chunks,
0 skipped, `points_count` 6705 = exact parity with dense `devrag_drama_1536`, status green.**

**Cloud Quarkus (2026-07-08): `devrag_quarkus_1536_h` — 438 docs + 129 config sections → 8028
chunks, `points_count` 8028 = exact parity with dense `devrag_oai_1536`, status green.** (First
attempt loaded 129/438 docs off a stale temp-dir clone cache — caught by the baseline-count diff,
fixed by purging `$TMPDIR/devrag-corpus`; the re-run's content-hash pre-check skipped all 4616
existing chunks at zero embedding cost. See RUNBOOK count-check guard + ROADMAP cloner-validation
item.)

## Why (ADR-017 D3 — Accepted 2026-07-08)

Two symptoms, one root cause — dense-only under-retrieval over Early-Modern verse:

1. **MCP `search_docs` returned `[]` on exact-quote queries** ("to thine own self be true", the
   CORS example): the OpenAI-calibrated 0.5 cosine floor filters out bge-m3 drama scores that
   legitimately sit below it.
2. **Drama citation correctness (cited-golden ~76%) is capped by the ~79%@8 retrieval-recall
   ceiling** — Opus 4.8+RAG grounds 97% and never fabricates, yet lands on the same 76%:
   correctness is recall-bound, not model-bound (`shakespeare-2026-07-07.md`).

Hybrid = dense cosine + BM25-style sparse (stateless `{tokenHash(u32) → termFreq}`, IDF applied
**server-side** by Qdrant's `Modifier.Idf`), fused **server-side with RRF** in one Query API call.
RRF scores are rank ordinals, not cosine, so the 0.5 floor doesn't apply to hybrid corpora — the
direct `search_docs` fix. Hypothesis: lexical match on rare archaic tokens ("Frailty", "dagger")
catches what paraphrase-vs-verse embedding misses → filtered recall and cited-golden move past 79%.

## Method

- Same 38-question golden set (`docs/eval/shakespeare.yaml`), same `character` filter workflow,
  same bge-m3 embeddings. Blue-green: `devrag_drama_1024` (dense, live) vs `devrag_drama_1024_h`
  (named dense+sparse vectors, same deterministic point ids, byte-identical payload —
  `PayloadCodecParityTest`).
- **Recall (free, no LLM):** `ShakespeareEvalTest.retrievalRecallDiagnostic` runs both passes
  through the production `RetrievalService` — dense boot, then hybrid boot
  (`app.rag.hybrid.corpora=drama`) — and logs per-question golden-rank movement plus
  recall@{8,20,40} side by side.
- **Citation arms:** `runCitationCostEval` re-run with `-Deval.hybrid=true` (results header records
  the mode). Only the RAG arms can move — no-RAG arms don't retrieve; re-running them adds cost,
  not signal.
- `search_docs` spot-checks before/after: `"to thine own self be true"` (drama) and the CORS
  configuration query (quarkus, once its `_h` lands).

## Measurement bug (first diagnostic run, 2026-07-08 — invalidated, kept for the record)

The first dense-vs-hybrid run returned **byte-identical numbers at every K** (30/33/37) and
identical per-question ranks — the tell that both passes ran the same code path. Proof: the test
log contains **zero** `Retrieving hybrid` lines and zero `devrag_drama_1024_h` mentions. Root
cause: the hybrid pass set `app.rag.hybrid.corpora=drama` via `SpringApplicationBuilder
.properties(...)` — lowest-precedence *defaultProperties* — and `application.yml` now defines
`app.rag.hybrid.corpora: []`, which outranks it. The exact same trap as the Day-12 eval minScore
bug. Fix: extra boot properties are passed as **command-line args** (`--key=value`, highest
precedence), and `bootHybrid()` asserts the property actually bound before measuring — a silently
unbound override now fails the test instead of reading as "hybrid didn't help".

## Results — retrieval recall, dense vs hybrid (measured 2026-07-08, 38 questions, `character` filter)

| K | dense (devrag_drama_1024) | hybrid (devrag_drama_1024_h) | Δ |
|---|---:|---:|---:|
| 5 | 21/38 (55%) | 21/38 (55%) | 0 |
| **8** | **30/38 (79%)** | **27/38 (71%)** | **−3** |
| 10 | 30/38 (79%) | 30/38 (79%) | 0 |
| **12** | **30/38 (79%)** | **34/38 (89%)** | **+4** |
| 14 | 32/38 (84%) | 35/38 (92%) | +3 |
| **16** | **33/38 (87%)** | **36/38 (95%)** | **+3** |
| 20 | 33/38 (87%) | 36/38 (95%) | +3 |
| 40 | 37/38 (97%) | 37/38 (97%) | 0 |

Dense baseline matches the documented D12.6 numbers exactly (~79%@8, 97%@40) — the probe is
stable across runs.

**Finding — hybrid trades head precision for tail recall.** RRF fuses the two arms with equal
rank weight, so at small K the noisy sparse arm dilutes a strong dense head (six questions slid
from ranks 4–7 to 8–12); from K=12 the lexical arm's deep rescues dominate and hybrid breaks the
79% dense ceiling (+10pp @12, +16pp @16 over the dense@8 ceiling that binds cited-golden).
The crossover is K=10. **Consequence shipped with the flip: `app.rag.hybrid.min-top-k: 12`** — a
retrieval-depth floor for hybrid corpora (a caller's smaller topK is raised; the answer path pays
~4 more chunks of context on drama, ~cents).

**Surprise worth recording:** the "Frailty" question — the ADR's poster child for lexical rescue —
got *worse* (rank 7 → 12): its golden speech contains "frailty" once, while sparse TF promotes
same-speaker speeches dense already ranked well. The hypothesis was right about the mechanism but
wrong about which questions win: the real winners were deep *semantic* misses with distinctive
tokens.

Notable per-question movements:

| Question (golden FTLN) | dense rank | hybrid rank |
|---|---:|---:|
| Othello — how he loved, final speech (3643) | 26 | **5** |
| Othello — why Desdemona fell in love with him (478) | 12 | **2** |
| Hamlet — opening line of the existence soliloquy (1762) | 22 | **3** |
| Hamlet — what Hamlet repeatedly tells Ophelia to do (1829) | not in top 40 | 37 |
| Hamlet — "Frailty" remarriage line (323) | 7 | 12 |
| Shrew — Petruchio's ask of Kate at the end (2516) | 22 | **lost (not in top 40)** |

## Results — citation arms, dense (2026-07-07) vs hybrid (2026-07-08, `-Deval.hybrid=true`)

**The ceiling broke.** Full run: `shakespeare-2026-07-08.md`. RAG arms retrieved hybrid at the
depth floor (12); recall@K landed at **89%** — exactly the diagnostic's hybrid@12 prediction.

| Arm | cited-golden dense → hybrid | citation-acc dense → hybrid | recall@K dense → hybrid | $/query dense → hybrid |
|---|---:|---:|---:|---:|
| haiku-rag | 74% → **84%** (+10pp) | 74% → 76% | 76% → **89%** | $0.0017 → $0.0027 |
| opus-rag | 76% → **87%** (+11pp) | 97% → 97% | 79% → **89%** | $0.0103 → $0.0166 |
| fable-rag | 39% → 42% ⚠ | 39% → 45% ⚠ | 79% → 89% | ⚠ parse-bound (17/38 answered) |

Notes: correctness moved, grounding didn't (opus stays 97% — it was never the bound), exactly the
recall-bound hypothesis. Cost rose with the deeper context (in-tok 1386→2361 haiku) — still cents.
haiku's cited-golden (84%) now *exceeds* its citation-acc (76%): FTLN correctness outran verbatim
quoting, which quote-real (76%) still binds. Fable rows remain output-parse artifacts, not
capability — excluded from claims.

## `search_docs` / demo before/after (cloud, 2026-07-08)

| Query | dense (0.5 floor) | hybrid (RRF, top-K) |
|---|---|---|
| "to thine own self be true" (drama, via MCP host) | `[]` | **golden Polonius speech retrieved** (Hamlet 1.3, "Yet here, Laertes…") |
| "default of quarkus.http.port" (UI) | refused (config chunk rank 6, cut by narrow topK) | **answers** (exact-token sparse match + depth-12 floor) |

**Follow-on gap found by the MCP spot-check and fixed same day:** `search_docs` returned the right
chunk but its JSON omitted the FTLN, so the host concluded "FTLN isn't indexed" and quoted FTLN
529 "from external scholarship" (corpus golden: 531) — the exact host-laundering anti-pattern.
Fix: `search_docs` results now server-hydrate `{play, character, ftln}` for drama chunks
(`SearchDocsResultTest`).

**Cloud cluster proof (2026-07-08, raw Query API, LLM-free):** a sparse-only RRF query for the
quote's token hashes against `devrag_drama_1536_h` returns the golden Polonius speech (Hamlet,
FTLN 531) at rank 2 on the managed cluster — server-side fusion + IDF confirmed working in cloud.
(Rank 1 was a long Friar Lawrence speech rich in `to/thine/be/true`-style tokens — the sparse
head-noise from the Finding above, which the dense leg fuses away in the real two-arm query.)
Full `search_docs`/REST spot-checks on the live demo confirmed both fixes (see the before/after
table above): the drama quote now retrieves its golden speech, and "default of
`quarkus.http.port`" answers where it previously refused.

## Trade-offs shipped with D3 (summary — full record in ADR-017 D3)

- Spring AI `QdrantVectorStore` bypassed on hybrid corpora (single-unnamed-dense only) → raw
  `io.qdrant:client` on write **and** read, behind the unchanged `VectorStoreWriter` /
  `RetrievalService` facades. Embedding-provider swappability preserved.
- Qdrant ≥ 1.10 required (server RRF + IDF). Local pin v1.18 ✓; managed cloud unpinned — verify
  before the cloud flip.
- Threshold semantics: cosine floor gates dense corpora only; hybrid is top-K cut only.
- TF×IDF, not full BM25 (no length normalization — stateless client by design); fine for short,
  length-uniform speech chunks.
- RRF over DBSF (score-scale-agnostic, matches the multi-hop fuser's mental model); DBSF parked.

## Eval-review notes folded in (from the 2026-07-07 run review)

- Arm prices are Anthropic **list** prices, verified 2026-07-08. Sonnet 5's intro $2/$10 promo
  (through 2026-08-31) is deliberately not used — list prices don't drift mid-series.
- **Fable rows are output-parse artifacts** (Fable narrates around the JSON envelope; 15/38
  answered @ 39% ≠ capability) — excluded from README claims until the arm gets constrained
  output.
- No Sonnet-5+RAG / free-Ollama / OpenAI **answer** arms: Haiku+RAG already saturates the recall
  ceiling, so more answer arms = cost without insight. Re-test "cheap model saturates recall" at
  the new hybrid ceiling — that's this experiment. OpenAI's role stays embeddings (already
  benchmarked: free `all-minilm` beat paid `text-embedding-3-small` on Recall@10).
