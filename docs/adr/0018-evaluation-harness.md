# ADR-018 — Evaluation harness: native Spring AI evaluators, golden set, ablation matrix (Day 9 + Day 10)

**Status:** Accepted
**Date:** Day 9 (harness core, retrieval + cost metrics) → Day 10 (faithfulness / relevance,
full ablation, findings)

## Context
The project's direction is now eval / measurement as the **spine** (Days 9–10), with Quarkus
AsciiDoc as the measurement corpus (ADR-017). Days 5–7 built toggles — query router (ADR-013),
multi-hop (ADR-014), `topK`, embedding-model swap (ADR-003) — but their value has been
*asserted*, not *measured*. This ADR locks an evaluation harness that quantifies retrieval and
answer quality across those toggles.

ADR-011 locked the RAG pipeline and its structured output (`LlmRagAnswer`, index-only
citations). The harness **measures that pipeline without changing it** — it drives the existing
`/api/query` path under varied config and scores the results.

## Decision

### D9.1 — Golden-set schema (choice b): `question` + `goldenSourceIds` (+ optional `goldenAnswer`)
`questions.yaml` entries carry:
- `question` (required),
- `goldenSourceIds` (required) — the source/chunk ids that *should* be retrieved,
- `goldenAnswer` (optional, on ~8 questions).

The optional answer is deliberate: it leaves room to bulk-add **source-id-only** questions later
(the earlier "choice a") with **no schema rework**. Retrieval metrics (Recall@K, MRR) need only
`goldenSourceIds`; answer metrics (faithfulness, relevance) use `goldenAnswer` where present and
skip questions where it is absent.

### D9.2 — Retrieval + cost metrics, plus query-path Micrometer timers
Day-9 metrics: **Recall@K**, **MRR** (retrieval quality vs `goldenSourceIds`), **latency**,
**token cost**. Query-path **Micrometer timers** (`retrievalMs` / `llmMs` / `tokens`) are
introduced here. This closes the per-request metric deferrals flagged across ADR-011 (the
retrievalMs/llmMs split it called "no longer possible without instrumenting advisor internals"),
ADR-013/014 (per-request / per-sub-query metrics), and ADR-015 (per-stream latency).

### D9.3 — Variant sweep reuses existing toggles (no new code paths)
The ablation matrix reuses the existing config switches — each cell is the *same* pipeline under
different config, which is exactly why those features were built as toggles:
- router on/off — `app.rag.router.enabled` (ADR-013),
- multihop on/off — `app.rag.multihop.enabled` (ADR-014),
- `topK ∈ {3, 5, 10}`,
- embedding model — OpenAI-1536 vs all-minilm-384 (ADR-003).

No new branches in the production pipeline; the harness only flips configuration and re-runs.

### D9.4 — Output: results markdown + narrative
Each run writes `docs/experiments/results-<date>.md`: a metrics table per variant + a short
"what I found" narrative. The date is part of the filename and is **passed in, not generated**
(the harness must be reproducible; runtime clock reads are avoided per the same reproducibility
discipline used elsewhere).

### D10.1 — Native Spring AI evaluators, no external frameworks
Answer-quality scoring uses Spring AI's native evaluators:
- `RelevancyEvaluator` — answer relevance,
- `FactCheckingEvaluator` — groundedness / hallucination.

Checker model: **Haiku by default** (reuses the cheap classifier-class model already wired,
ADR-013 D13.1); **Bespoke Minicheck optional** as a comparison checker. **No external / Python
eval frameworks** (Ragas, DeepEval, etc.) — the stack stays JVM-native, which is part of the
project's "integration, not just usage" thesis.

### D10.2 — Full ablation run + findings writeup
Day 10 runs the **full matrix** with faithfulness + answer-relevance (D10.1) added to the Day-9
retrieval/cost metrics, and writes the findings narrative. Full metric set:
**Recall@K, MRR, latency, token cost, faithfulness, answer-relevance.**

### D10.3 — Reference-based answer-correctness judge
**Decision.** A **third** answer-quality metric beyond D10.1's two stock evaluators: a bespoke
`AnswerCorrectnessJudge` (Haiku) scores the answer against the authored `goldenAnswer`, on the
9-question `goldenAnswer` subset (D9.1), reported as a **per-cell pass-rate %** alongside
faithfulness and relevance.

**Rationale.** D10.1's two evaluators are both **reference-free** — `RelevancyEvaluator` scores the
answer against the question + retrieved context, `FactCheckingEvaluator` scores it against the
retrieved context; **neither consumes `goldenAnswer`**. They answer "is the answer grounded /
on-topic", not "is it actually **right** vs the reference". Correctness is a distinct,
interview-salient axis — and the **only** metric that uses the authored reference answers, which
would otherwise sit unused beyond manual spot-checks.

**Implementation.** A bespoke bean, **not** a Spring AI `Evaluator`. The `EvaluationRequest` contract
is reference-free *by shape* — `userText` + context `dataList` + `response`, with **no reference
slot**; routing the reference through `dataList` would abuse the context slot (the stock evaluators
read it as *retrieved context*, not *ground truth*). The judge instead takes
`(question, goldenAnswer, answer)` explicitly and emits the **same `Verdict(pass, score)`** shape the
two stock evaluators reduce to, so all three aggregate uniformly into the per-cell pass-rate columns
(D10.2).

**Alternatives.**
- **`Evaluator` with the reference passed via `dataList`** — reject; abuses the context slot,
  conflating ground truth with retrieved context and misusing the stock contract.
- **Skip it — leave `goldenAnswer` for manual review only** — reject; wastes the authored references
  and drops the headline answer-quality axis ("is it correct") from the ablation table.
- **External correctness framework (Ragas answer-correctness, etc.)** — reject; a second runtime and
  language, against the JVM-native thesis (D10.1).

**Cross-refs:** D9.1 (the `goldenAnswer` subset this consumes), D10.1 (the two reference-free
evaluators it complements), D10.2 (the per-cell pass-rate aggregation it feeds).

## Alternatives considered
- **External eval framework (Ragas / DeepEval, Python)** — reject. Adds a second runtime and
  language; Spring AI ships native evaluators (D10.1) and staying JVM-native is part of the
  thesis.
- **Source-id-only golden set (choice a) as the only schema** — reject as sole schema, adopt as
  a subset. Optional `goldenAnswer` (choice b) measures answer quality on a handful now while
  leaving cheap bulk-add of source-id-only questions later (D9.1).
- **LLM-graded everything (no `goldenSourceIds`)** — reject. Retrieval metrics (Recall@K / MRR)
  need ground-truth ids; LLM-graded relevance alone cannot tell whether the *right chunks* were
  retrieved.
- **Bespoke Minicheck as the default checker** — park as optional. Haiku is already wired and
  cheap; Minicheck is an opt-in comparison, not the default (D10.1).
- **New eval-only code paths in the pipeline** — reject. Reusing config toggles (D9.3) keeps the
  thing measured identical to the thing shipped.

## Cross-references
- **ADR-011** — RAG pipeline + `LlmRagAnswer` structured output. The harness measures this
  pipeline unchanged and consumes its answer + citations. The retrievalMs-vs-llmMs split that
  ADR-011 called unresolvable without advisor instrumentation is approached here via query-path
  Micrometer timers (D9.2).
- **ADR-003** — embedding-provider toggle is one sweep axis (D9.3).
- **ADR-013 / ADR-014** — router / multihop toggles are sweep axes; their deferred per-request
  and per-sub-query metrics are introduced here (D9.2).
- **ADR-015** — per-stream latency deferral folds into the query-path timers (D9.2).
- **ADR-017** — Quarkus is the measurement corpus; the eval lab runs over `CorpusSource` impl #1.

## Consequences
- **Days 5–7 features become measured, not asserted** — the results table is a primary interview
  artifact.
- **Query-path Micrometer timers close the per-request metric deferrals** carried since
  ADR-011/013/014/015.
- **Adding a sweep axis = adding a config value, not a code path** (D9.3) — the harness scales
  cheaply.
- **The golden set is extensible** — source-id-only questions bulk-add with no rework (D9.1).
- **JVM-native eval (no Python)** keeps the stack coherent with the project thesis.
- **Deferred:** larger golden set; the Minicheck checker comparison; rerank evaluation once eval
  shows top-k redundancy (ties to the "rerank on the fused pool" item in CLAUDE.md §12).
