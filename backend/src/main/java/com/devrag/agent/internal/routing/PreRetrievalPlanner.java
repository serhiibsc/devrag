package com.devrag.agent.internal.routing;

import com.devrag.agent.CorpusKeys;
import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.MultihopProperties;
import com.devrag.agent.internal.SubQueryPlan;
import com.devrag.agent.internal.routing.RoutingDecision.Label;
import com.devrag.common.CorpusIds;
import com.devrag.retrieval.FilterSpec;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.rag.Query;
import org.springframework.stereotype.Component;

/**
 * Pure pre-retrieval decision logic, shared by the REST/MCP advisor path and the eval harness.
 * {@link #plan(Query)} resolves routing ({@code topK}), multi-hop decomposition, and (in auto mode)
 * the corpus + filter, returning them as context entries — it writes nothing to a request or MDC,
 * so it is path-agnostic. Router, decomposer, corpus-router and filter-extractor run as independent
 * Haiku calls fired in parallel on {@code multihopExecutor} and joined; each is individually
 * fail-safe, so a blip falls back to its default rather than failing the request.
 */
@Slf4j
@Component
public class PreRetrievalPlanner {

    private final QueryClassifier classifier;
    private final QueryDecomposer decomposer;
    private final CorpusRouter corpusRouter;
    private final FilterExtractor filterExtractor;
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
            FilterExtractor filterExtractor,
            ExecutorService multihopExecutor,
            MultihopProperties multihopProps,
            RoutingProperties routingProps) {
        this.classifier = classifier;
        this.decomposer = decomposer;
        this.corpusRouter = corpusRouter;
        this.filterExtractor = filterExtractor;
        this.multihopExecutor = multihopExecutor;
        this.multihopEnabled = multihopProps.enabled();
        this.routerEnabled = routingProps.router().enabled();
        this.broadTopK = routingProps.router().topK().broad();
        this.specificTopK = routingProps.router().topK().specific();
        this.corpusRouterEnabled = routingProps.corpusRouter().enabled();
    }

    /** Context entries to merge into the retriever-visible context; never mutates {@code query}. */
    public Map<String, Object> plan(Query query) {
        var text = query.text();
        // Explicit caller-supplied topK already sitting in the context short-circuits the router.
        boolean explicitTopK = query.context().containsKey(RoutingKeys.CTX_TOP_K);
        boolean willClassifyRoute = routerEnabled && !explicitTopK;

        // Corpus routing fires only when the caller explicitly opted into "auto" (a pinned corpus
        // or none costs no extra LLM call), keeping the default Quarkus path unchanged.
        var requestedCorpus = corpusOf(query.context());
        boolean auto = corpusRouterEnabled && CorpusIds.AUTO.equalsIgnoreCase(requestedCorpus);

        var futures = fireWaves(text, willClassifyRoute, auto);
        var pending = futures.pending();
        if (pending.length > 0) {
            CompletableFuture.allOf(pending).join();
        }

        var plan = new HashMap<String, Object>();
        planRouting(plan, explicitTopK, futures.route());
        planMultihop(plan, futures.decompose());
        planCorpus(plan, text, auto, requestedCorpus, futures);
        return plan;
    }

    /**
     * Wave 1: independent Haiku calls in parallel on virtual threads; each future is null when its
     * branch is not needed. The whole-query corpus + filter are resolved speculatively in auto mode
     * so the common atomic path stays a single wave (see {@link #planCorpus}).
     */
    private PlanFutures fireWaves(String text, boolean willClassifyRoute, boolean auto) {
        return new PlanFutures(
                willClassifyRoute ? async(() -> classify(text)) : null,
                multihopEnabled ? async(() -> decompose(text)) : null,
                auto ? async(() -> routeCorpus(text)) : null,
                auto ? async(() -> extractFilter(text)) : null);
    }

    /** The four speculative wave-1 futures; any is null when its branch is not needed. */
    private record PlanFutures(
            @Nullable CompletableFuture<RoutingDecision> route,
            @Nullable CompletableFuture<Decomposition> decompose,
            @Nullable CompletableFuture<String> corpus,
            @Nullable CompletableFuture<FilterSpec> filter) {

        CompletableFuture<?>[] pending() {
            return Stream.of(route, decompose, corpus, filter)
                    .filter(Objects::nonNull)
                    .toArray(CompletableFuture<?>[]::new);
        }
    }

    private <T> CompletableFuture<T> async(Supplier<T> task) {
        return CompletableFuture.supplyAsync(task, multihopExecutor);
    }

    private static @Nullable String corpusOf(Map<String, Object> context) {
        return context.get(CorpusKeys.CTX_CORPUS) instanceof String s ? s : null;
    }

    /**
     * Resolves the corpus (and, in auto mode, the drama filter and federated per-sub-query plans).
     *
     * <ul>
     *   <li><b>Not auto</b> — a pinned corpus is left as the advisor wrote it; a stale {@code
     *       "auto"} with corpus routing disabled resolves to the default so the retriever never
     *       sees the sentinel. No chip.
     *   <li><b>Auto + atomic</b> (one sub-query) — the whole query routes to one corpus (fast path,
     *       no per-sub calls); a drama corpus also carries the speculatively-inferred filter.
     *   <li><b>Auto + compositional</b> (&gt;1 sub-query) — each sub-query routes to its own corpus
     *       and (for drama) gets its own inferred filter → {@code CTX_SUB_PLANS}; {@code
     *       CTX_CORPUS} is set to the whole-query route as a concrete fallback so {@code "auto"}
     *       never leaks.
     * </ul>
     *
     * <p>The "Sources" chip is derived downstream from the {@link CorpusKeys#DOC_CORPUS} stamp on
     * the retrieved documents (auto mode only), not written here — the routed set isn't the same as
     * the corpora that actually returned grounding chunks, and doc metadata reaches the streaming
     * path where the advisor context does not.
     */
    private void planCorpus(
            Map<String, Object> plan,
            String text,
            boolean auto,
            @Nullable String requestedCorpus,
            PlanFutures futures) {
        if (!auto) {
            if (CorpusIds.AUTO.equalsIgnoreCase(requestedCorpus)) {
                plan.put(CorpusKeys.CTX_CORPUS, CorpusIds.DEFAULT);
            }
            return;
        }

        var wholeCorpus = Objects.requireNonNull(futures.corpus()).join();
        var decomposeFuture = futures.decompose();
        var subQueries =
                decomposeFuture != null ? decomposeFuture.join().subQueries() : List.of(text);

        // A concrete corpus so the retriever never sees the "auto" sentinel.
        plan.put(CorpusKeys.CTX_CORPUS, wholeCorpus);

        if (subQueries.size() <= 1) {
            var filterFuture = futures.filter();
            FilterSpec filter =
                    CorpusIds.DRAMA.equalsIgnoreCase(wholeCorpus) && filterFuture != null
                            ? filterFuture.join()
                            : FilterSpec.none();
            if (!filter.isEmpty()) {
                plan.put(CorpusKeys.CTX_FILTER, filter);
            }
            return;
        }

        plan.put(CorpusKeys.CTX_SUB_PLANS, federate(subQueries));
    }

    /** Routes + infers a filter for each sub-query concurrently → one plan per sub-query. */
    private List<SubQueryPlan> federate(List<String> subQueries) {
        var futures = subQueries.stream().map(sub -> async(() -> planSub(sub))).toList();
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        return futures.stream().map(CompletableFuture::join).toList();
    }

    /** One sub-query's plan: its corpus, plus an inferred filter only when it routed to drama. */
    private SubQueryPlan planSub(String sub) {
        var corpus = routeCorpus(sub);
        var filter =
                CorpusIds.DRAMA.equalsIgnoreCase(corpus) ? extractFilter(sub) : FilterSpec.none();
        return new SubQueryPlan(sub, corpus, filter);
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

    /** Filter-extractor fail-safe: a blip infers no filter (retrieval is never starved). */
    private FilterSpec extractFilter(String query) {
        try {
            return filterExtractor.extract(query);
        } catch (RuntimeException e) {
            log.warn("filter-extract-failed query='{}' err={}; no filter", query, e.getMessage());
            return FilterSpec.none();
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

        var decision = Objects.requireNonNull(routeFuture).join();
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

        var subQueries = decomposeFuture.join().subQueries();
        boolean enabled = subQueries.size() > 1;

        plan.put(MultihopKeys.CTX_ENABLED, enabled);
        plan.put(MultihopKeys.CTX_SUB_QUERIES, subQueries);
        plan.put(MultihopKeys.CTX_SUB_QUERY_COUNT, subQueries.size());

        log.debug("multihop decision enabled={} subQueries={}", enabled, subQueries.size());
    }

    /** Router fail-safe: a classifier blip falls back to the SPECIFIC default topK. */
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
