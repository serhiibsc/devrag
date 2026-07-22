package com.devrag.agent.internal.retrieval;

import static java.util.concurrent.CompletableFuture.supplyAsync;

import com.devrag.agent.CorpusKeys;
import com.devrag.agent.MetricNames;
import com.devrag.agent.MetricsKeys;
import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.MultihopProperties;
import com.devrag.agent.internal.SubQueryPlan;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;

/**
 * Multi-hop {@link DocumentRetriever} wrapper. RAA sees one retriever bean; sub-query fan-out + RRF
 * fusion are internal. Reads the decomposition the advisor wrote into {@link Query#context()}:
 * bypasses to the inner retriever when multi-hop is off or ≤1 sub-query, else retrieves each
 * sub-query in parallel and fuses.
 *
 * <p>Each sub-query reuses the original context but overrides {@code routing.topK=perSubTopK} so
 * the inner retriever needs no change. Fusion counts go back into the query context for the
 * response metadata; {@code Document.score} is never overwritten (fused score → {@code rrf_score}).
 */
@Slf4j
public class MultiHopRetriever implements DocumentRetriever {

    private final DocumentRetriever inner;
    private final ExecutorService multihopExecutor;
    private final int rrfK;
    private final int postFusionCap;
    private final int perSubTopK;
    private final int crossCorpusMinPerSub;
    private final RrfFuser fuser;
    private final MeterRegistry meterRegistry;

    public MultiHopRetriever(
            DocumentRetriever inner,
            ExecutorService multihopExecutor,
            MultihopProperties props,
            RrfFuser fuser,
            MeterRegistry meterRegistry) {
        this.inner = inner;
        this.multihopExecutor = multihopExecutor;
        this.rrfK = props.rrfK();
        this.postFusionCap = props.postFusionCap();
        this.perSubTopK = props.perSubTopK();
        this.crossCorpusMinPerSub = props.crossCorpusMinPerSub();
        this.fuser = fuser;
        this.meterRegistry = meterRegistry;
    }

    /**
     * Times the full per-request retrieval: records {@code devrag.rag.retrieval} and writes the raw
     * millis into {@link Query#context()} under {@link MetricsKeys#RETRIEVAL_MS} so {@code
     * RagService} can derive {@code llmMs}. Wrapping here (the {@code @Primary} wrapper, not the
     * inner retriever) captures the whole cost including multi-hop fan-out — which runs in
     * parallel, so wall-clock ≈ one retrieval. Tagged only by {@code routing.label} (low
     * cardinality), never topK/query.
     */
    @Override
    public List<Document> retrieve(Query query) {
        long start = System.nanoTime();
        try {
            return retrieveInternal(query);
        } finally {
            long nanos = System.nanoTime() - start;

            Timer.builder(MetricNames.RETRIEVAL)
                    .tag("routing", routingLabel(query))
                    .register(meterRegistry)
                    .record(nanos, TimeUnit.NANOSECONDS);

            query.context().put(MetricsKeys.RETRIEVAL_MS, nanos / 1_000_000);
        }
    }

    private List<Document> retrieveInternal(Query query) {
        var subQueries = subQueriesOf(query);
        boolean enabled = Boolean.TRUE.equals(query.context().get(MultihopKeys.CTX_ENABLED));
        if (!enabled || subQueries.size() <= 1) {
            return inner.retrieve(query); // bypass = the exact single-query path
        }

        var subPlans = subPlansOf(query);
        var rankedLists = fanOut(subRequestsOf(query, subQueries, subPlans));
        int preFusionCount = rankedLists.stream().mapToInt(List::size).sum();

        // Cross-corpus fan-out gets the fairness floor so one corpus can't starve the other;
        // single-corpus fan-out fuses floor-free (its eval baseline is unchanged).
        int minPerList = crossCorpus(subPlans) ? crossCorpusMinPerSub : 0;
        var fused = fuser.fuse(rankedLists, rrfK, postFusionCap, minPerList);
        writeFusionCounts(query, preFusionCount, fused.size());

        log.debug(
                "multihop retrieve subQueries={} crossCorpus={} minPerList={} preFusion={}"
                        + " postFusion={}",
                rankedLists.size(),
                minPerList > 0,
                minPerList,
                preFusionCount,
                fused.size());
        return fused;
    }

    /**
     * Federated plans (auto mode) pin each sub-query's own corpus + filter; absent otherwise, each
     * sub-query inherits the parent's single corpus (unchanged behavior).
     */
    private List<Query> subRequestsOf(
            Query query, List<String> subQueries, List<SubQueryPlan> subPlans) {
        return subPlans.isEmpty()
                ? subQueries.stream().map(sub -> subQueryFrom(query, sub)).toList()
                : subPlans.stream().map(plan -> subQueryFrom(query, plan)).toList();
    }

    /**
     * One parallel retrieval per sub-query (topK overridden to perSubTopK), joined to ranked lists.
     */
    private List<List<Document>> fanOut(List<Query> subReqs) {
        var futures =
                subReqs.stream()
                        .map(sub -> supplyAsync(() -> inner.retrieve(sub), multihopExecutor))
                        .toList();
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        return futures.stream().map(CompletableFuture::join).toList();
    }

    /** Fusion counts → the (mutable) query context, for the response metadata. */
    private static void writeFusionCounts(Query query, int preFusionCount, int postFusionCount) {
        query.context().put(MultihopKeys.CTX_PRE_FUSION_COUNT, preFusionCount);
        query.context().put(MultihopKeys.CTX_POST_FUSION_COUNT, postFusionCount);
    }

    /** True when the federated plans span more than one distinct corpus. */
    private static boolean crossCorpus(List<SubQueryPlan> subPlans) {
        return subPlans.stream().map(p -> p.corpusId()).distinct().count() > 1;
    }

    /**
     * Low-cardinality timer tag: the classifier label, or {@code "none"} when the router didn't
     * run.
     */
    private static String routingLabel(Query query) {
        var label = query.context().get(RoutingKeys.CTX_LABEL);
        return label instanceof String s && !s.isBlank() ? s : "none";
    }

    /** Reads the sub-query list from context; tolerant of a missing/ill-typed value. */
    @SuppressWarnings("unchecked")
    private static List<String> subQueriesOf(Query query) {
        var raw = query.context().get(MultihopKeys.CTX_SUB_QUERIES);
        return raw instanceof List<?> list ? (List<String>) list : List.of();
    }

    /** Reads the federated per-sub-query plans; empty when not in auto-mode fan-out. */
    @SuppressWarnings("unchecked")
    private static List<SubQueryPlan> subPlansOf(Query query) {
        var raw = query.context().get(CorpusKeys.CTX_SUB_PLANS);
        return raw instanceof List<?> list ? (List<SubQueryPlan>) list : List.of();
    }

    /** Base per-sub context: the parent's context plus the multi-hop topK + source overrides. */
    private Map<String, Object> subContext(Query original) {
        var ctx = new HashMap<String, Object>(original.context());
        ctx.put(RoutingKeys.CTX_TOP_K, perSubTopK);
        ctx.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_MULTIHOP_SUB);
        return ctx;
    }

    /** Sub-query Query: original context preserved, but topK + source overridden to multi-hop's. */
    private Query subQueryFrom(Query original, String subText) {
        return Query.builder()
                .text(subText)
                .history(original.history())
                .context(subContext(original))
                .build();
    }

    /**
     * Federated sub-query Query: also pins this sub-query's own corpus + filter (overriding the
     * parent's inherited single corpus/filter), so each sub-query retrieves from the corpus the
     * router chose for it.
     */
    private Query subQueryFrom(Query original, SubQueryPlan plan) {
        var ctx = subContext(original);
        ctx.put(CorpusKeys.CTX_CORPUS, plan.corpusId());
        ctx.put(CorpusKeys.CTX_FILTER, plan.filter());
        return Query.builder().text(plan.text()).history(original.history()).context(ctx).build();
    }
}
