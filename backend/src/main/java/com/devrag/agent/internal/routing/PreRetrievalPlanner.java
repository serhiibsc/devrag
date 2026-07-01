package com.devrag.agent.internal.routing;

import com.devrag.agent.CorpusKeys;
import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.MultihopProperties;
import com.devrag.agent.internal.routing.RoutingDecision.Label;
import com.devrag.common.CorpusIds;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.rag.Query;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Pure pre-retrieval decision logic, shared by the REST/MCP advisor path and the eval harness.
 * {@link #plan(Query)} resolves routing ({@code topK}) and multi-hop decomposition ({@code
 * subQueries}) and returns them as context entries — it writes nothing to a request or MDC, so it
 * is path-agnostic. Callers merge the map into the context the retriever reads (advisor → {@code
 * ChatClientRequest}, harness → {@code Query}).
 *
 * <p>Router and decomposer are independent Haiku calls fired in parallel on {@code
 * multihopExecutor} and joined. The decomposer always runs when multi-hop is enabled (not coupled
 * to the router's verdict); {@code multihop.enabled} is set true only when it yields &gt;1
 * sub-query.
 *
 * <p>Routing precedence: router disabled → {@code source=default}; caller-supplied {@code topK} →
 * {@code source=explicit}, skip classify (decomposer still runs); else classify → {@code
 * source=router}. Fail-safe: router throws → SPECIFIC default topK; decomposer throws → multi-hop
 * off for the request.
 */
@Slf4j
@Component
public class PreRetrievalPlanner {

    private final QueryClassifier classifier;
    private final QueryDecomposer decomposer;
    private final CorpusRouter corpusRouter;
    private final ExecutorService multihopExecutor;
    private final boolean routerEnabled;
    private final boolean multihopEnabled;
    private final boolean corpusRouterEnabled;
    private final int broadTopK;
    private final int specificTopK;

    public PreRetrievalPlanner(
            QueryClassifier classifier,
            QueryDecomposer decomposer,
            CorpusRouter corpusRouter,
            ExecutorService multihopExecutor,
            MultihopProperties multihopProps,
            @Value("${app.rag.router.enabled:true}") boolean routerEnabled,
            @Value("${app.rag.router.top-k.broad:10}") int broadTopK,
            @Value("${app.rag.router.top-k.specific:3}") int specificTopK,
            @Value("${app.rag.corpus-router.enabled:true}") boolean corpusRouterEnabled) {
        this.classifier = classifier;
        this.decomposer = decomposer;
        this.corpusRouter = corpusRouter;
        this.multihopExecutor = multihopExecutor;
        this.routerEnabled = routerEnabled;
        this.multihopEnabled = multihopProps.enabled();
        this.corpusRouterEnabled = corpusRouterEnabled;
        this.broadTopK = broadTopK;
        this.specificTopK = specificTopK;
    }

    /** Context entries to merge into the retriever-visible context; never mutates {@code query}. */
    public Map<String, Object> plan(Query query) {
        String text = query.text();
        // Explicit caller-supplied topK already sitting in the context short-circuits the router.
        boolean explicitTopK = query.context().containsKey(RoutingKeys.CTX_TOP_K);
        boolean willClassifyRoute = routerEnabled && !explicitTopK;

        // Corpus routing fires only when the caller explicitly opted into "auto" (a pinned corpus
        // or
        // none costs no extra LLM call), keeping the default Quarkus path unchanged.
        String requestedCorpus = corpusOf(query.context());
        boolean routeCorpus =
                corpusRouterEnabled && CorpusIds.AUTO.equalsIgnoreCase(requestedCorpus);

        // Independent Haiku calls in parallel on virtual threads; each future is null when its
        // branch is not needed this request, so the join below is a no-op for it.
        CompletableFuture<RoutingDecision> routeFuture =
                willClassifyRoute
                        ? CompletableFuture.supplyAsync(() -> classify(text), multihopExecutor)
                        : null;
        CompletableFuture<Decomposition> decomposeFuture =
                multihopEnabled
                        ? CompletableFuture.supplyAsync(() -> decompose(text), multihopExecutor)
                        : null;
        CompletableFuture<String> corpusFuture =
                routeCorpus
                        ? CompletableFuture.supplyAsync(() -> routeCorpus(text), multihopExecutor)
                        : null;

        CompletableFuture<?>[] pending =
                Stream.of(routeFuture, decomposeFuture, corpusFuture)
                        .filter(Objects::nonNull)
                        .toArray(CompletableFuture<?>[]::new);
        if (pending.length > 0) {
            CompletableFuture.allOf(pending).join();
        }

        Map<String, Object> plan = new HashMap<>();
        planRouting(plan, explicitTopK, routeFuture);
        planMultihop(plan, decomposeFuture);
        planCorpus(plan, requestedCorpus, corpusFuture);
        return plan;
    }

    private static @Nullable String corpusOf(Map<String, Object> context) {
        return context.get(CorpusKeys.CTX_CORPUS) instanceof String s ? s : null;
    }

    /**
     * Resolves the {@code "auto"} corpus sentinel to a concrete id. A pinned corpus (or none) is
     * left untouched — the advisor already carries it, or the retriever defaults. When {@code
     * "auto"} was requested but corpus routing is disabled, it resolves to the default so the
     * retriever never sees the sentinel.
     */
    private void planCorpus(
            Map<String, Object> plan,
            @Nullable String requestedCorpus,
            @Nullable CompletableFuture<String> corpusFuture) {
        if (corpusFuture != null) {
            plan.put(CorpusKeys.CTX_CORPUS, corpusFuture.join());
        } else if (CorpusIds.AUTO.equalsIgnoreCase(requestedCorpus)) {
            plan.put(CorpusKeys.CTX_CORPUS, CorpusIds.DEFAULT);
        }
    }

    /** Corpus-router fail-safe: a blip falls back to the default corpus. */
    private String routeCorpus(String query) {
        try {
            return corpusRouter.route(query);
        } catch (RuntimeException e) {
            log.warn(
                    "corpus-route-failed query='{}' err={}; fail-safe DEFAULT",
                    query,
                    e.getMessage());
            return CorpusIds.DEFAULT;
        }
    }

    private void planRouting(
            Map<String, Object> plan,
            boolean explicitTopK,
            @Nullable CompletableFuture<RoutingDecision> routeFuture) {
        if (!routerEnabled) {
            plan.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_DEFAULT);
            return;
        }
        if (explicitTopK) {
            // topK already in the caller's context; only stamp its provenance.
            plan.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_EXPLICIT);
            return;
        }

        RoutingDecision decision = Objects.requireNonNull(routeFuture).join();
        int resolved = decision.label() == Label.BROAD ? broadTopK : specificTopK;

        plan.put(RoutingKeys.CTX_TOP_K, resolved);
        plan.put(RoutingKeys.CTX_LABEL, decision.label().name());
        plan.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_ROUTER);

        log.debug(
                "router decision label={} topK={} confidence={} rationale='{}'",
                decision.label(),
                resolved,
                decision.confidence(),
                decision.rationale());
    }

    private void planMultihop(
            Map<String, Object> plan, @Nullable CompletableFuture<Decomposition> decomposeFuture) {
        if (decomposeFuture == null) {
            plan.put(MultihopKeys.CTX_ENABLED, false);
            return;
        }

        List<String> subQueries = decomposeFuture.join().subQueries();
        boolean enabled = subQueries.size() > 1;

        plan.put(MultihopKeys.CTX_ENABLED, enabled);
        plan.put(MultihopKeys.CTX_SUB_QUERIES, subQueries);
        plan.put(MultihopKeys.CTX_SUB_QUERY_COUNT, subQueries.size());

        log.debug("multihop decision enabled={} subQueries={}", enabled, subQueries.size());
    }

    /** Router fail-safe: a classifier blip falls back to Day-5 default (SPECIFIC topK). */
    private RoutingDecision classify(String query) {
        try {
            return classifier.classify(query);
        } catch (RuntimeException e) {
            log.warn(
                    "router-classify-failed query='{}' err={}; fail-safe SPECIFIC",
                    query,
                    e.getMessage());
            return new RoutingDecision(Label.SPECIFIC, 0.0, "router-classify-failed; fail-safe");
        }
    }

    /** Decomposer fail-safe: double-guard around the already-fail-safe service. */
    private Decomposition decompose(String query) {
        try {
            return decomposer.decompose(query);
        } catch (RuntimeException e) {
            log.warn(
                    "decompose-failed query='{}' err={}; multihop disabled", query, e.getMessage());
            return new Decomposition(List.of(query), "decompose-failed; fail-safe");
        }
    }
}
