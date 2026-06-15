package com.devrag.agent.internal;

import com.devrag.agent.MetricsKeys;
import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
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
 * Multi-hop {@link DocumentRetriever} wrapper (ADR-014). RAA sees one retriever bean; sub-query
 * fan-out + RRF fusion are internal. Reads the decomposition the advisor wrote into {@link
 * Query#context()} (RAA propagates it — verified against M8 source): bypasses to the inner
 * retriever when multi-hop is off or ≤1 sub-query (the unchanged Day-5 path), else retrieves each
 * sub-query in parallel and fuses.
 *
 * <p>Each sub-query reuses the original context but overrides {@code routing.topK=perSubTopK} so
 * the Day-5 inner retriever needs no change (D6.4). Fusion counts go back into the query context
 * for the response metadata; {@code Document.score} is never overwritten (fused score → {@code
 * rrf_score}).
 */
@Slf4j
class MultiQueryDocumentRetriever implements DocumentRetriever {

    private final DocumentRetriever inner;
    private final ExecutorService multihopExecutor;
    private final int rrfK;
    private final int postFusionCap;
    private final int perSubTopK;
    private final RrfFuser fuser;
    private final MeterRegistry meterRegistry;

    MultiQueryDocumentRetriever(
            DocumentRetriever inner,
            ExecutorService multihopExecutor,
            int rrfK,
            int postFusionCap,
            int perSubTopK,
            RrfFuser fuser,
            MeterRegistry meterRegistry) {
        this.inner = inner;
        this.multihopExecutor = multihopExecutor;
        this.rrfK = rrfK;
        this.postFusionCap = postFusionCap;
        this.perSubTopK = perSubTopK;
        this.fuser = fuser;
        this.meterRegistry = meterRegistry;
    }

    /**
     * Times the full per-request retrieval (ADR-018): records {@code devrag.rag.retrieval} and
     * writes the raw millis into {@link Query#context()} under {@link MetricsKeys#RETRIEVAL_MS} so
     * {@code RagService} can derive {@code llmMs}. Wrapping here (the {@code @Primary} wrapper, not
     * the inner retriever) captures the whole cost including multi-hop fan-out — which runs in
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
            Timer.builder("devrag.rag.retrieval")
                    .tag("routing", routingLabel(query))
                    .register(meterRegistry)
                    .record(nanos, TimeUnit.NANOSECONDS);
            query.context().put(MetricsKeys.RETRIEVAL_MS, nanos / 1_000_000);
        }
    }

    private List<Document> retrieveInternal(Query query) {
        List<String> subQueries = subQueriesOf(query);
        boolean enabled = Boolean.TRUE.equals(query.context().get(MultihopKeys.CTX_ENABLED));

        if (!enabled || subQueries.size() <= 1) {
            // Bypass: single-query path. The inner retriever reads routing.topK as in Day 5.
            return inner.retrieve(query);
        }

        // Fan out: one parallel retrieval per sub-query, each with topK overridden to perSubTopK.
        List<CompletableFuture<List<Document>>> futures = new ArrayList<>(subQueries.size());
        for (String sub : subQueries) {
            Query subQuery = subQueryFrom(query, sub);
            futures.add(
                    CompletableFuture.supplyAsync(
                            () -> inner.retrieve(subQuery), multihopExecutor));
        }
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();

        List<List<Document>> rankedLists = new ArrayList<>(futures.size());
        int preFusionCount = 0;
        for (CompletableFuture<List<Document>> f : futures) {
            List<Document> docs = f.join();
            rankedLists.add(docs);
            preFusionCount += docs.size();
        }

        List<Document> fused = fuser.fuse(rankedLists, rrfK, postFusionCap);

        // Write counts back into the (mutable) query context for the response metadata.
        query.context().put(MultihopKeys.CTX_PRE_FUSION_COUNT, preFusionCount);
        query.context().put(MultihopKeys.CTX_POST_FUSION_COUNT, fused.size());

        log.debug(
                "multihop retrieve subQueries={} preFusion={} postFusion={}",
                subQueries.size(),
                preFusionCount,
                fused.size());
        return fused;
    }

    /**
     * Low-cardinality timer tag: the classifier label, or {@code "none"} when the router didn't
     * run.
     */
    private static String routingLabel(Query query) {
        Object label = query.context().get(RoutingKeys.CTX_LABEL);
        return label instanceof String s && !s.isBlank() ? s : "none";
    }

    /** Reads the sub-query list from context; tolerant of a missing/ill-typed value. */
    @SuppressWarnings("unchecked")
    private static List<String> subQueriesOf(Query query) {
        Object raw = query.context().get(MultihopKeys.CTX_SUB_QUERIES);
        return raw instanceof List<?> list ? (List<String>) list : List.of();
    }

    /** Sub-query Query: original context preserved, but topK + source overridden to multi-hop's. */
    private Query subQueryFrom(Query original, String subText) {
        Map<String, Object> ctx = new HashMap<>(original.context());
        ctx.put(RoutingKeys.CTX_TOP_K, perSubTopK);
        ctx.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_MULTIHOP_SUB);
        return Query.builder().text(subText).history(original.history()).context(ctx).build();
    }
}
