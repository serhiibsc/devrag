package com.devrag.agent.internal;

import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.RoutingDecision.Label;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Pre-retrieval advisor (ADR-013/014). Runs before RAA ({@link #CLASSIFY_ORDER} &lt; RAA's 0) and
 * writes the routing decision ({@code topK}) and multi-hop decomposition ({@code subQueries}) into
 * the request's advisor context, which RAA propagates to the retriever — Spring AI's native
 * inter-advisor seam (no thread-local / request-scoped bean / advisor reconstruction).
 *
 * <p>Router and decomposer are independent Haiku calls fired in parallel on {@code
 * multihopExecutor} and joined. The decomposer always runs when multi-hop is enabled (not coupled
 * to the router's verdict); {@code multihop.enabled} is set true only when it yields &gt;1
 * sub-query.
 *
 * <p>Routing precedence at write-time: router disabled → {@code source=default}; caller-supplied
 * {@code topK} → {@code source=explicit}, skip classify (decomposer still runs); else classify →
 * {@code source=router}.
 *
 * <p>Fail-safe: router throws → SPECIFIC default topK; decomposer throws → multi-hop off for the
 * request. Neither breaks the request. MDC values written in {@code before()}, cleared in {@code
 * after()}; {@code DevRagApplication} registers the keys for Reactor propagation onto RAA's {@code
 * ai-advisor-N} executor.
 */
@Slf4j
@Component
public class PreRetrievalClassificationAdvisor implements BaseAdvisor {

    /** RAA's {@code getOrder()} is {@code 0}; we must run before it. */
    private static final int CLASSIFY_ORDER = -100;

    private final QueryClassifier classifier;
    private final QueryDecomposer decomposer;
    private final ExecutorService multihopExecutor;
    private final boolean routerEnabled;
    private final boolean multihopEnabled;
    private final int broadTopK;
    private final int specificTopK;

    PreRetrievalClassificationAdvisor(
            QueryClassifier classifier,
            QueryDecomposer decomposer,
            ExecutorService multihopExecutor,
            MultihopProperties multihopProps,
            @Value("${app.rag.router.enabled:true}") boolean routerEnabled,
            @Value("${app.rag.router.top-k.broad:10}") int broadTopK,
            @Value("${app.rag.router.top-k.specific:3}") int specificTopK) {
        this.classifier = classifier;
        this.decomposer = decomposer;
        this.multihopExecutor = multihopExecutor;
        this.routerEnabled = routerEnabled;
        this.multihopEnabled = multihopProps.enabled();
        this.broadTopK = broadTopK;
        this.specificTopK = specificTopK;
    }

    @Override
    public int getOrder() {
        return CLASSIFY_ORDER;
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        // request.context() may be unmodifiable — always copy before mutating.
        Map<String, Object> ctx = new HashMap<>(request.context());
        String query = request.prompt().getUserMessage().getText();

        // Whether the router will classify: enabled AND no explicit caller-supplied topK.
        boolean explicitTopK = ctx.containsKey(RoutingKeys.CTX_TOP_K);
        boolean willClassifyRoute = routerEnabled && !explicitTopK;

        // Fan out the two independent Haiku calls in parallel on virtual threads. Each future is
        // null when its classification is not needed this request (router short-circuited, or
        // multi-hop disabled), so the join below is a no-op for that branch.
        CompletableFuture<RoutingDecision> routeFuture =
                willClassifyRoute
                        ? CompletableFuture.supplyAsync(() -> classify(query), multihopExecutor)
                        : null;
        CompletableFuture<Decomposition> decomposeFuture =
                multihopEnabled
                        ? CompletableFuture.supplyAsync(() -> decompose(query), multihopExecutor)
                        : null;

        // Await whichever futures we actually launched (Stream.of + filter handles the nulls; the
        // two futures have different element types, so we collect them as CompletableFuture<?>).
        CompletableFuture<?>[] pending =
                Stream.of(routeFuture, decomposeFuture)
                        .filter(Objects::nonNull)
                        .toArray(CompletableFuture<?>[]::new);
        if (pending.length > 0) {
            CompletableFuture.allOf(pending).join();
        }

        writeRouting(ctx, explicitTopK, routeFuture);
        writeMultihop(ctx, decomposeFuture);

        return request.mutate().context(ctx).build();
    }

    /** Day-5 routing write. Mirrors the original three-branch precedence. */
    private void writeRouting(
            Map<String, Object> ctx,
            boolean explicitTopK,
            CompletableFuture<RoutingDecision> routeFuture) {
        if (!routerEnabled) {
            ctx.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_DEFAULT);
            MDC.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_DEFAULT);
            return;
        }
        if (explicitTopK) {
            // REST/MCP layer already wrote an explicit topK; respect it, skip the classifier.
            ctx.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_EXPLICIT);
            MDC.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_EXPLICIT);
            MDC.put(RoutingKeys.CTX_TOP_K, String.valueOf(ctx.get(RoutingKeys.CTX_TOP_K)));
            return;
        }

        // Router branch: routeFuture is non-null here (willClassifyRoute was true).
        RoutingDecision decision = routeFuture.join();
        int resolved = decision.label() == Label.BROAD ? broadTopK : specificTopK;

        ctx.put(RoutingKeys.CTX_TOP_K, resolved);
        ctx.put(RoutingKeys.CTX_LABEL, decision.label().name());
        ctx.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_ROUTER);

        MDC.put(RoutingKeys.CTX_TOP_K, String.valueOf(resolved));
        MDC.put(RoutingKeys.CTX_LABEL, decision.label().name());
        MDC.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_ROUTER);

        log.debug(
                "router decision label={} topK={} confidence={} rationale='{}'",
                decision.label(),
                resolved,
                decision.confidence(),
                decision.rationale());
    }

    /** Day-6 multi-hop write. {@code enabled} only when the decomposer split into >1 sub-query. */
    private void writeMultihop(
            Map<String, Object> ctx, CompletableFuture<Decomposition> decomposeFuture) {
        if (decomposeFuture == null) {
            // Multi-hop globally disabled.
            ctx.put(MultihopKeys.CTX_ENABLED, false);
            MDC.put(MultihopKeys.CTX_SUB_QUERY_COUNT, "0");
            return;
        }

        List<String> subQueries = decomposeFuture.join().subQueries();
        boolean enabled = subQueries.size() > 1;

        ctx.put(MultihopKeys.CTX_ENABLED, enabled);
        ctx.put(MultihopKeys.CTX_SUB_QUERIES, subQueries);
        ctx.put(MultihopKeys.CTX_SUB_QUERY_COUNT, subQueries.size());
        MDC.put(MultihopKeys.CTX_SUB_QUERY_COUNT, String.valueOf(subQueries.size()));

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

    @Override
    public ChatClientResponse after(ChatClientResponse chatClientResponse, AdvisorChain chain) {
        // Per-request cleanup: tomcat threads are pooled, so leftover routing.*/multihop.* MDC from
        // request N must not leak into request N+1's logs (CorrelationIdFilter only clears
        // correlationId).
        MDC.remove(RoutingKeys.CTX_TOP_K);
        MDC.remove(RoutingKeys.CTX_LABEL);
        MDC.remove(RoutingKeys.CTX_SOURCE);
        MDC.remove(MultihopKeys.CTX_SUB_QUERY_COUNT);
        MDC.remove(MultihopKeys.CTX_PRE_FUSION_COUNT);
        MDC.remove(MultihopKeys.CTX_POST_FUSION_COUNT);
        return chatClientResponse;
    }
}
