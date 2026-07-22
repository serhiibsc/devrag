package com.devrag.agent.internal.routing;

import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.AdvisorOrders;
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
 * Pre-retrieval advisor: runs before RAA, delegates the routing/decomposition decision to {@link
 * PreRetrievalPlanner}, and writes the resulting context entries into the request's advisor context
 * for RAA to propagate to the retriever.
 *
 * <p>Owns the pooled-thread MDC lifecycle the pure planner stays clear of: mirrors the decision to
 * MDC in {@code before()}, clears it in {@code after()}, and re-clears on entry — so a prior
 * request whose {@code after()} was skipped (its chain threw) can't leak {@code routing.*} into
 * this one's logs.
 */
@Slf4j
@Component
public class PreRetrievalClassificationAdvisor implements BaseAdvisor {

    private final PreRetrievalPlanner planner;

    PreRetrievalClassificationAdvisor(PreRetrievalPlanner planner) {
        this.planner = planner;
    }

    /** Runs before RAA; see {@link AdvisorOrders}. */
    @Override
    public int getOrder() {
        return AdvisorOrders.CLASSIFICATION;
    }

    // Spring AI seam: context() is Map<String,@Nullable Object> and getText() is @Nullable —
    // framework nullability NullAway can't reconcile here.
    @SuppressWarnings("NullAway")
    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        // Route on the rewritten standalone query when the contextualizer produced one, else the
        // verbatim user message — so routing and retrieval run on the same resolved question.
        var rewritten = request.context().get(RoutingKeys.CTX_RETRIEVAL_QUERY);
        String text =
                rewritten instanceof String standalone && !standalone.isBlank()
                        ? standalone
                        : request.prompt().getUserMessage().getText();
        var query = Query.builder().text(text).context(request.context()).build();

        var ctx = new HashMap<String, Object>(request.context());
        ctx.putAll(planner.plan(query));
        mirrorToMdc(ctx);
        return request.mutate().context(ctx).build();
    }

    private static void mirrorToMdc(Map<String, Object> ctx) {
        clearMdc(); // a prior request whose after() was skipped may have left stale keys here
        MDC.put(RoutingKeys.CTX_SOURCE, String.valueOf(ctx.get(RoutingKeys.CTX_SOURCE)));
        mirrorIfPresent(ctx, RoutingKeys.CTX_TOP_K);
        mirrorIfPresent(ctx, RoutingKeys.CTX_LABEL);
        MDC.put(
                MultihopKeys.CTX_SUB_QUERY_COUNT,
                String.valueOf(ctx.getOrDefault(MultihopKeys.CTX_SUB_QUERY_COUNT, 0)));
    }

    private static void mirrorIfPresent(Map<String, Object> ctx, String key) {
        var value = ctx.get(key);
        if (value != null) {
            MDC.put(key, String.valueOf(value));
        }
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        clearMdc();
        return response;
    }

    /** Removes every routing/multihop MDC key this advisor and the retriever may have set. */
    private static void clearMdc() {
        MDC.remove(RoutingKeys.CTX_TOP_K);
        MDC.remove(RoutingKeys.CTX_LABEL);
        MDC.remove(RoutingKeys.CTX_SOURCE);
        MDC.remove(MultihopKeys.CTX_SUB_QUERY_COUNT);
        MDC.remove(MultihopKeys.CTX_PRE_FUSION_COUNT);
        MDC.remove(MultihopKeys.CTX_POST_FUSION_COUNT);
    }
}
