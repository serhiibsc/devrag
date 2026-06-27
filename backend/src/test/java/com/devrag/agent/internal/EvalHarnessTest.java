package com.devrag.agent.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.DevRagApplication;
import com.devrag.agent.RagService;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.routing.PreRetrievalPlanner;
import com.devrag.common.QueryRequest;
import com.devrag.common.QueryResponse;
import com.devrag.eval.AnswerCorrectnessJudge;
import com.devrag.eval.CellResult;
import com.devrag.eval.EvalMetrics;
import com.devrag.eval.EvalQuestion;
import com.devrag.eval.EvalQuestionLoader;
import com.devrag.eval.EvalVariant;
import com.devrag.eval.ReportMeta;
import com.devrag.eval.ResultsWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.FactCheckingEvaluator;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Eval-harness skeleton (ADR-018, Step 3b). Boots one lean app context per embedding × router ×
 * multi-hop combination, pulls the shared {@link PreRetrievalPlanner} + the {@code @Primary} {@link
 * DocumentRetriever}, and probes the golden set — the seam onto which Step 4 (Recall@K / MRR) and
 * Step 5 ({@code RagService} answer + faithfulness) attach.
 *
 * <p>{@code @Tag("eval")} → excluded from CI (see java-conventions {@code excludeTags("eval")}).
 * These boots need live infra: {@code EmbedDimGuard}'s {@code @PostConstruct} (invariant 11)
 * asserts the embedding dim against the Qdrant collection at startup, so a context will not start
 * without Qdrant up and the matching collection ingested. Precondition: ingest both collections
 * into <em>local</em> Qdrant — {@code local} → Ollama/{@code devrag_bge_384}, {@code localai} →
 * OpenAI/{@code devrag_oai_1536}.
 *
 * <p>Booted web-less ({@code web-application-type=none}) and without the MCP profiles — 8 lean
 * boots instead of full ones, no port clash across the sequential boots; each context is closed
 * before the next.
 */
@Tag("eval")
class EvalHarnessTest {

    private final Logger log = LoggerFactory.getLogger(EvalHarnessTest.class);

    /** Embedding × router × multi-hop — the boot-level axes (topK varies per request within). */
    private record ContextKey(String profile, boolean router, boolean multihop) {}

    @Test
    void runAblationSweep() {
        // Fail fast (D9.4): require -Deval.date before any boot, not after.
        String date = ResultsWriter.requireDate();

        List<EvalQuestion> questions = new EvalQuestionLoader().load(goldenSet());
        // Answer-evaluated subset (C, D9.4): the curated goldenAnswer questions — deterministic,
        // and
        // the same set Day-10 faithfulness/relevance runs on. Spans broad/specific/compositional so
        // router & multi-hop latency deltas still show.
        List<EvalQuestion> answerSubset =
                questions.stream().filter(q -> q.goldenAnswer() != null).toList();

        List<CellResult> results = new ArrayList<>();

        // The 12 cells collapse to 8 context boots; only router-off/multihop-off contexts carry
        // multiple cells (the topK sweep). Order preserved for a stable run log.
        Map<ContextKey, List<EvalVariant>> byContext =
                EvalVariant.matrix().stream()
                        .collect(
                                Collectors.groupingBy(
                                        v ->
                                                new ContextKey(
                                                        v.embeddingProfile(),
                                                        v.routerEnabled(),
                                                        v.multihopEnabled()),
                                        LinkedHashMap::new,
                                        Collectors.toList()));

        for (var entry : byContext.entrySet()) {
            ContextKey key = entry.getKey();
            log.info("booting eval context {}", key);
            try (ConfigurableApplicationContext ctx = boot(key)) {
                PreRetrievalPlanner planner = ctx.getBean(PreRetrievalPlanner.class);
                DocumentRetriever retriever = ctx.getBean(DocumentRetriever.class);
                RagService rag = ctx.getBean(RagService.class);
                ChatClient chatClient = ctx.getBean(ChatClient.class);
                // Day-10 answer-quality judges (ADR-018): @Profile("eval")-gated beans, present
                // because boot() activates the eval profile. Faithfulness + relevance are stock
                // Spring AI evaluators; correctness is the bespoke reference-based judge.
                Evaluators evaluators =
                        new Evaluators(
                                ctx.getBean(FactCheckingEvaluator.class),
                                ctx.getBean(RelevancyEvaluator.class),
                                ctx.getBean(AnswerCorrectnessJudge.class));

                for (EvalVariant cell : entry.getValue()) {
                    // Retrieval probe — full question set.
                    List<Double> recalls = new ArrayList<>();
                    List<Double> rrs = new ArrayList<>();
                    for (EvalQuestion q : questions) {
                        List<String> rankedFiles =
                                retrievedFilePaths(planner, retriever, q.question(), cell.topK());
                        Set<String> golden = Set.copyOf(q.goldenSourceIds());

                        // K = the variant's retrieval depth: explicit topK for router-off cells,
                        // else the realized result count (router/multihop own the depth). Printed
                        // per row — higher-depth rows recall more by construction, which is the
                        // point of the axis. MRR is K-free, so it's the cross-cell comparable.
                        int k = cell.topK() != null ? cell.topK() : rankedFiles.size();
                        double recall = EvalMetrics.recallAtK(rankedFiles, golden, k);
                        double rr = EvalMetrics.reciprocalRank(rankedFiles, golden);
                        recalls.add(recall);
                        rrs.add(rr);

                        log.info(
                                "retrieval cell={} K={} recall={} rr={} q='{}'",
                                cell.label(),
                                k,
                                recall,
                                rr,
                                q.question());
                    }

                    // Full-pipeline probe — answer subset only: latency + tokens (D
                    // own-measurement) plus the three answer-quality judges (Day-10, ADR-018).
                    List<AnswerSample> samples = new ArrayList<>();
                    for (EvalQuestion q : answerSubset) {
                        AnswerSample s =
                                answerProbe(
                                        planner, retriever, rag, chatClient, evaluators, cell, q);
                        if (s != null) {
                            samples.add(s);
                        }
                    }

                    results.add(aggregate(cell, recalls, rrs, samples));
                }
            } catch (Exception e) {
                // A boot/infra failure for one context must not lose the cells already gathered —
                // log and move on; the report is written below with whatever completed.
                log.error(
                        "eval context {} failed — skipping its cells: {}", key, e.getMessage(), e);
            }
        }

        ReportMeta meta =
                new ReportMeta(
                        date,
                        "3.36.0",
                        questions.size(),
                        answerSubset.size(),
                        "claude-sonnet-4-6",
                        "OpenAI text-embedding-3-small (1536d)",
                        "Ollama all-minilm (384d)");
        if (results.isEmpty()) {
            throw new IllegalStateException(
                    "No cells completed — every context failed (check infra / API credits above).");
        }
        Path written = ResultsWriter.write(experimentsDir(), meta, results);
        log.info(
                "results written to {} ({}/{} cells completed)",
                written,
                results.size(),
                EvalVariant.matrix().size());
    }

    /** Aggregates one cell's per-question samples into a results row. */
    private static CellResult aggregate(
            EvalVariant cell, List<Double> recalls, List<Double> rrs, List<AnswerSample> samples) {
        List<Long> latencies = samples.stream().map(AnswerSample::totalMs).toList();
        double meanIn = meanInt(samples.stream().map(AnswerSample::inputTokens).toList());
        double meanOut = meanInt(samples.stream().map(AnswerSample::outputTokens).toList());
        return new CellResult(
                embeddingLabel(cell.embeddingProfile()),
                cell.routerEnabled(),
                cell.multihopEnabled(),
                kLabel(cell),
                mean(recalls),
                mean(rrs),
                passRate(samples, AnswerSample::faithful),
                passRate(samples, AnswerSample::relevant),
                passRate(samples, AnswerSample::correct),
                p50(latencies),
                meanIn,
                meanOut,
                estimatedUsd(meanIn, meanOut));
    }

    /** Share of the cell's surviving samples the given judge passed (0 if none survived). */
    private static double passRate(List<AnswerSample> samples, Predicate<AnswerSample> flag) {
        return samples.isEmpty()
                ? 0.0
                : (double) samples.stream().filter(flag).count() / samples.size();
    }

    /** Depth lever actually used: per-sub (multi-hop owns it) → auto (router) → the swept topK. */
    private static String kLabel(EvalVariant cell) {
        if (cell.multihopEnabled()) {
            return "per-sub";
        }
        if (cell.routerEnabled()) {
            return "auto";
        }
        return String.valueOf(cell.topK());
    }

    private static String embeddingLabel(String profile) {
        return "localai".equals(profile) ? "oai-1536" : "bge-384";
    }

    private static double mean(List<Double> values) {
        return values.isEmpty()
                ? 0.0
                : values.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
    }

    private static double meanInt(List<Integer> values) {
        return values.isEmpty()
                ? 0.0
                : values.stream().mapToInt(Integer::intValue).average().orElse(0.0);
    }

    /** Median latency (p50, nearest-rank) — long-tailed, so mean would mislead. */
    private static long p50(List<Long> values) {
        if (values.isEmpty()) {
            return 0L;
        }
        List<Long> sorted = values.stream().sorted().toList();
        return sorted.get(sorted.size() / 2);
    }

    private static Path experimentsDir() {
        // goldenSet() = .../docs/eval/questions.yaml → .../docs → .../docs/experiments
        return goldenSet().getParent().getParent().resolve("experiments");
    }

    /**
     * The 4 cells dropped from the matrix as a single invariant (ADR-014 D6.4): under multi-hop the
     * wrapper overrides each sub-query with {@code per-sub-top-k}, so a call-level topK must not
     * change retrieval. If this fails, the per-sub override is leaking and the dropped cells were
     * not actually redundant.
     */
    @Test
    void multihopRetrieval_isInvariantToCallTopK() {
        try (ConfigurableApplicationContext ctx = boot(new ContextKey("local", false, true))) {
            PreRetrievalPlanner planner = ctx.getBean(PreRetrievalPlanner.class);
            DocumentRetriever retriever = ctx.getBean(DocumentRetriever.class);

            String compositional =
                    "How do I configure a datasource and use it with Hibernate ORM Panache?";
            List<String> atThree = retrievedFilePaths(planner, retriever, compositional, 3);
            List<String> atTen = retrievedFilePaths(planner, retriever, compositional, 10);

            assertThat(atThree).isEqualTo(atTen);
        }
    }

    /**
     * One full answer-subset sample (Day-10, ADR-018):
     *
     * <ol>
     *   <li><b>(a)</b> plan→retrieve → {@code contextDocs}: a deterministic re-run of the
     *       production advisor→retriever flow, standing in for the documents the answer was
     *       grounded on — the context both stock evaluators judge against.
     *   <li><b>(b)</b> {@code RagService.answer} → answer prose + latency + tokens
     *       (own-measurement, no registry scrape). Stateless — no {@code X-Session-Id}, so no
     *       memory advisor (deterministic, ADR-015 D7.7). {@code cell.topK()} is the router-off
     *       overlay; null for router-on / multi-hop cells, which own the depth.
     *   <li><b>(c)</b> three judges: {@link FactCheckingEvaluator} (faithfulness: answer ⊨
     *       contextDocs), {@link RelevancyEvaluator} (relevance: answer in line with contextDocs
     *       for the question), and {@link AnswerCorrectnessJudge} (correctness: answer vs the
     *       curated {@code goldenAnswer} — only when present, which on this subset is all 9).
     * </ol>
     *
     * <p>A failure in (a)/(b) drops the whole sample (returns null) — one API blip mid-sweep must
     * not discard the work already gathered. Each judge in (c) is guarded independently: a judge
     * blip records a non-pass for that one metric rather than discarding the latency/token sample.
     */
    private @Nullable AnswerSample answerProbe(
            PreRetrievalPlanner planner,
            DocumentRetriever retriever,
            RagService rag,
            ChatClient chatClient,
            Evaluators evaluators,
            EvalVariant cell,
            EvalQuestion q) {
        try {
            // (a) deterministic context — the docs the answer is grounded on.
            List<Document> contextDocs =
                    retrievedDocuments(planner, retriever, q.question(), cell.topK());

            // (b) full pipeline answer + own-measured latency/tokens.
            QueryRequest request = new QueryRequest(q.question(), cell.topK());
            long start = System.nanoTime();
            QueryResponse response = rag.answer(request, chatClient);
            long totalMs = (System.nanoTime() - start) / 1_000_000;
            int inTokens = response.metadata().inputTokens();
            int outTokens = response.metadata().outputTokens();
            String answer = response.answer();

            // (c) faithfulness, relevance, correctness — each guarded.
            boolean faithful =
                    passes(
                            () ->
                                    evaluators
                                            .faithfulness()
                                            .evaluate(new EvaluationRequest(contextDocs, answer))
                                            .isPass(),
                            "faithfulness",
                            cell,
                            q);
            boolean relevant =
                    passes(
                            () ->
                                    evaluators
                                            .relevance()
                                            .evaluate(
                                                    new EvaluationRequest(
                                                            q.question(), contextDocs, answer))
                                            .isPass(),
                            "relevance",
                            cell,
                            q);
            // Correctness needs the reference; the subset guarantees it, but guard for safety.
            String golden = q.goldenAnswer();
            boolean correct =
                    golden != null
                            && passes(
                                    () ->
                                            evaluators
                                                    .correctness()
                                                    .judge(q.question(), golden, answer)
                                                    .pass(),
                                    "correctness",
                                    cell,
                                    q);

            log.info(
                    "answer cell={} totalMs={} inTokens={} outTokens={} usd~={} faith={} rel={}"
                            + " corr={} q='{}'",
                    cell.label(),
                    totalMs,
                    inTokens,
                    outTokens,
                    estimatedUsd(inTokens, outTokens),
                    faithful,
                    relevant,
                    correct,
                    q.question());
            return new AnswerSample(totalMs, inTokens, outTokens, faithful, relevant, correct);
        } catch (RuntimeException e) {
            // One bad call (e.g. an API outage mid-sweep) must not discard 40 min of work — drop
            // the sample and keep going; the cell aggregates over whatever samples survived.
            log.warn(
                    "answer probe failed cell={} q='{}': {}",
                    cell.label(),
                    q.question(),
                    e.getMessage());
            return null;
        }
    }

    /** Runs one judge, defaulting to a non-pass (with a warning) if it throws. */
    private boolean passes(BooleanSupplier judge, String metric, EvalVariant cell, EvalQuestion q) {
        try {
            return judge.getAsBoolean();
        } catch (RuntimeException e) {
            log.warn(
                    "eval {} failed cell={} q='{}': {}",
                    metric,
                    cell.label(),
                    q.question(),
                    e.getMessage());
            return false;
        }
    }

    /** The three answer-quality judges, pulled once per context boot. */
    private record Evaluators(
            FactCheckingEvaluator faithfulness,
            RelevancyEvaluator relevance,
            AnswerCorrectnessJudge correctness) {}

    private record AnswerSample(
            long totalMs,
            int inputTokens,
            int outputTokens,
            boolean faithful,
            boolean relevant,
            boolean correct) {}

    // Anthropic Claude Sonnet list price, USD per 1M tokens, as of 2026-06 — a dated convenience
    // for
    // the narrative only; tokens are the durable, drift-free number. Re-check before quoting.
    private static final double USD_PER_MTOK_INPUT = 3.0;
    private static final double USD_PER_MTOK_OUTPUT = 15.0;

    private static double estimatedUsd(double inputTokens, double outputTokens) {
        return (inputTokens * USD_PER_MTOK_INPUT + outputTokens * USD_PER_MTOK_OUTPUT)
                / 1_000_000.0;
    }

    /** Plans + retrieves for one question, mirroring the production advisor→retriever flow. */
    private static List<Document> retrievedDocuments(
            PreRetrievalPlanner planner,
            DocumentRetriever retriever,
            String questionText,
            @Nullable Integer topK) {
        Map<String, Object> context = new HashMap<>();
        if (topK != null) {
            context.put(RoutingKeys.CTX_TOP_K, topK);
        }
        Query query = Query.builder().text(questionText).context(context).build();
        query.context().putAll(planner.plan(query));
        return retriever.retrieve(query);
    }

    /** The retrieved {@code file_path}s, ranked — the Recall@K / MRR input. */
    private static List<String> retrievedFilePaths(
            PreRetrievalPlanner planner,
            DocumentRetriever retriever,
            String questionText,
            @Nullable Integer topK) {
        return retrievedDocuments(planner, retriever, questionText, topK).stream()
                .map(d -> String.valueOf(d.getMetadata().get("file_path")))
                .toList();
    }

    private static ConfigurableApplicationContext boot(ContextKey key) {
        return new SpringApplicationBuilder(DevRagApplication.class)
                // `eval` activates EvalEvaluatorsConfig (faithfulness/relevance judges, ADR-018):
                // they are profile-gated so prod/smoke boots stay inert. Composes with the
                // embedding
                // profile (local/localai).
                .profiles(key.profile(), "eval")
                .properties(
                        "spring.main.web-application-type=none",
                        "app.rag.router.enabled=" + key.router(),
                        "app.rag.multihop.enabled=" + key.multihop(),
                        // Eval-only: Recall@K / MRR are ranking metrics and must see the true
                        // top-k.
                        // The prod 0.5 floor is OpenAI-calibrated; applied to all-minilm-384 (lower
                        // score range) it near-empties retrieval and confounds the embedding axis.
                        // Prod keeps 0.5 (a precision guard); the eval measures depth, not
                        // precision.
                        "app.rag.similarity-threshold=0")
                .run();
    }

    /** Repo-root doc artifact; tests run from backend/, so walk up to find it. */
    private static Path goldenSet() {
        Path start = Path.of("").toAbsolutePath();
        for (Path p = start; p != null; p = p.getParent()) {
            Path candidate = p.resolve("docs/eval/questions.yaml");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("docs/eval/questions.yaml not found from " + start);
    }
}
