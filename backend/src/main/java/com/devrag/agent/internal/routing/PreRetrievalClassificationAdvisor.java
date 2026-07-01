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
 * Pre-retrieval advisor. Runs before RAA ({@link #CLASSIFY_ORDER} &lt; RAA's 0). Delegates the
 * routing/decomposition decision to {@link PreRetrievalPlanner} and writes the resulting context
 * entries into the request's advisor context, which RAA propagates to the retriever — Spring AI's
 * native inter-advisor seam.
 *
 * <p>This class owns the pooled-thread lifecycle concerns the pure planner stays clear of: it
 * mirrors the decision into MDC in {@code before()} and clears it in {@code after()} (tomcat
 * threads are pooled, so {@code routing.*}/{@code multihop.*} from request N must not leak into
 * N+1's logs). {@code DevRagApplication} registers the keys for Reactor propagation onto RAA's
 * {@code ai-advisor-N} executor.
 *
 * <p>Cleanup is belt-and-suspenders: {@code before()} also clears the keys <em>on entry</em> before
 * mirroring. If a prior request's chain threw, its {@code after()} is skipped and stale keys remain
 * on this pooled thread; because {@code topK}/{@code label} are mirrored only-when-present, an
 * absent key this request would otherwise inherit the previous value. Clearing on entry makes each
 * request self-healing regardless of how the previous one terminated.
 */
@Slf4j
@Component
public class PreRetrievalClassificationAdvisor implements BaseAdvisor {

    private final PreRetrievalPlanner planner;

    PreRetrievalClassificationAdvisor(PreRetrievalPlanner planner) {
        this.planner = planner;
    }

    /**
     * Runs before RAA ({@link AdvisorOrders#RETRIEVAL_AUGMENTATION}); see {@link AdvisorOrders}.
     */
    @Override
    public int getOrder() {
        return AdvisorOrders.CLASSIFICATION;
    }

    // Spring AI interop: Query.builder().context() wants Map<String,Object> but request.context()
    // is
    // Map<String,@Nullable Object>, and getUserMessage().getText() is @Nullable — framework-API
    // nullability NullAway can't reconcile at this seam.
    @SuppressWarnings("NullAway")
    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        // Classify/decompose the rewritten standalone query when the contextualizer produced one
        // (CTX_RETRIEVAL_QUERY), else the verbatim user message — mirrors the RAA query transformer
        // so retrieval and routing run on the same resolved question (verbatim-memory decouple).
        Object rewritten = request.context().get(RoutingKeys.CTX_RETRIEVAL_QUERY);
        String text =
                rewritten instanceof String standalone && !standalone.isBlank()
                        ? standalone
                        : request.prompt().getUserMessage().getText();
        Query query = Query.builder().text(text).context(request.context()).build();

        var ctx = new HashMap<String, Object>(request.context());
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
        // Clear on entry: a prior request whose after() was skipped (exception in the chain) may
        // have left stale routing.*/multihop.* on this pooled thread, and mirrorIfPresent would not
        // overwrite an absent key — leaking the previous value into this request's logs.
        clearMdc();

        var ctxSourceValue = String.valueOf(ctx.get(RoutingKeys.CTX_SOURCE));
        var ctxSubQueryCountValue =
                String.valueOf(ctx.getOrDefault(MultihopKeys.CTX_SUB_QUERY_COUNT, 0));

        MDC.put(RoutingKeys.CTX_SOURCE, ctxSourceValue);
        mirrorIfPresent(ctx, RoutingKeys.CTX_TOP_K);
        mirrorIfPresent(ctx, RoutingKeys.CTX_LABEL);
        MDC.put(MultihopKeys.CTX_SUB_QUERY_COUNT, ctxSubQueryCountValue);
    }

    private static void mirrorIfPresent(Map<String, Object> ctx, String key) {
        Object value = ctx.get(key);
        if (value != null) {
            MDC.put(key, String.valueOf(value));
        }
    }

    @Override
    public ChatClientResponse after(ChatClientResponse chatClientResponse, AdvisorChain chain) {
        clearMdc();
        return chatClientResponse;
    }

    /** Removes every routing and multihop MDC key this advisor (and the retriever) may have set. */
    private static void clearMdc() {
        MDC.remove(RoutingKeys.CTX_TOP_K);
        MDC.remove(RoutingKeys.CTX_LABEL);
        MDC.remove(RoutingKeys.CTX_SOURCE);
        MDC.remove(MultihopKeys.CTX_SUB_QUERY_COUNT);
        MDC.remove(MultihopKeys.CTX_PRE_FUSION_COUNT);
        MDC.remove(MultihopKeys.CTX_POST_FUSION_COUNT);
    }
}
