package com.devrag.agent.internal;

import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import java.util.HashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.rag.Query;
import org.springframework.stereotype.Component;

/**
 * Pre-retrieval advisor (ADR-013/014). Runs before RAA ({@link #CLASSIFY_ORDER} &lt; RAA's 0).
 * Delegates the routing/decomposition decision to {@link PreRetrievalPlanner} and writes the
 * resulting context entries into the request's advisor context, which RAA propagates to the
 * retriever — Spring AI's native inter-advisor seam.
 *
 * <p>This class owns the pooled-thread lifecycle concerns the pure planner stays clear of: it
 * mirrors the decision into MDC in {@code before()} and clears it in {@code after()} (tomcat
 * threads are pooled, so {@code routing.*}/{@code multihop.*} from request N must not leak into
 * N+1's logs). {@code DevRagApplication} registers the keys for Reactor propagation onto RAA's
 * {@code ai-advisor-N} executor.
 */
@Slf4j
@Component
public class PreRetrievalClassificationAdvisor implements BaseAdvisor {

    /** RAA's {@code getOrder()} is {@code 0}; we must run before it. */
    private static final int CLASSIFY_ORDER = -100;

    private final PreRetrievalPlanner planner;

    PreRetrievalClassificationAdvisor(PreRetrievalPlanner planner) {
        this.planner = planner;
    }

    @Override
    public int getOrder() {
        return CLASSIFY_ORDER;
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        String text = request.prompt().getUserMessage().getText();
        Query query = Query.builder().text(text).context(request.context()).build();

        // request.context() may be unmodifiable — copy before merging the plan.
        Map<String, Object> ctx = new HashMap<>(request.context());
        ctx.putAll(planner.plan(query));
        mirrorToMdc(ctx);

        return request.mutate().context(ctx).build();
    }

    /**
     * Mirrors the resolved context into MDC. {@code routing.source} is always set; {@code topK} /
     * {@code label} are mirrored only when present (absent in the default / explicit branches);
     * {@code subQueryCount} defaults to {@code 0} when multi-hop is globally disabled (no context
     * entry) — reproducing the pre-extraction MDC exactly.
     */
    private static void mirrorToMdc(Map<String, Object> ctx) {
        MDC.put(RoutingKeys.CTX_SOURCE, String.valueOf(ctx.get(RoutingKeys.CTX_SOURCE)));
        mirrorIfPresent(ctx, RoutingKeys.CTX_TOP_K);
        mirrorIfPresent(ctx, RoutingKeys.CTX_LABEL);
        MDC.put(
                MultihopKeys.CTX_SUB_QUERY_COUNT,
                String.valueOf(ctx.getOrDefault(MultihopKeys.CTX_SUB_QUERY_COUNT, 0)));
    }

    private static void mirrorIfPresent(Map<String, Object> ctx, String key) {
        Object value = ctx.get(key);
        if (value != null) {
            MDC.put(key, String.valueOf(value));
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
