package com.devrag;

import static com.devrag.common.Mdc.CORRELATION_ID;
import static com.devrag.common.Mdc.SESSION_ID;
import static com.devrag.common.Mdc.STREAMING;

import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import io.micrometer.context.ContextRegistry;
import org.slf4j.MDC;
import reactor.core.publisher.Hooks;

/**
 * Bridges request-scoped MDC keys across Reactor thread boundaries. Invoked from {@code
 * DevRagApplication.main} <em>before</em> {@code SpringApplication.run}: the registration is a
 * JVM-global Reactor switch that must take effect before any scheduler processes a signal (e.g. RAA
 * running {@code DocumentRetriever} on its {@code ai-advisor-N} TaskExecutor, where {@code
 * MDC.get(CORRELATION_ID)} would otherwise be null), so it cannot wait for context refresh.
 *
 * <p>Extracted from {@code main()} to keep the application entry point free of this infrastructure
 * plumbing while preserving the pre-{@code run()} timing.
 */
final class ContextPropagation {

    private ContextPropagation() {}

    /** Enables automatic ThreadLocal propagation and registers every request-scoped MDC key. */
    static void enable() {
        Hooks.enableAutomaticContextPropagation();
        var registry = ContextRegistry.getInstance();
        registerRequestKeys(registry);
        registerRetrievalKeys(registry);
    }

    /** correlationId / session.id / streaming — set on the servlet thread, read on the SSE Flux. */
    private static void registerRequestKeys(ContextRegistry registry) {
        registerMdcKey(registry, CORRELATION_ID);
        registerMdcKey(registry, SESSION_ID);
        registerMdcKey(registry, STREAMING);
    }

    /** routing.* / multihop.* — so the ai-advisor-N retrieval log line carries them too. */
    private static void registerRetrievalKeys(ContextRegistry registry) {
        registerMdcKey(registry, RoutingKeys.CTX_TOP_K);
        registerMdcKey(registry, RoutingKeys.CTX_LABEL);
        registerMdcKey(registry, RoutingKeys.CTX_SOURCE);
        registerMdcKey(registry, MultihopKeys.CTX_ENABLED);
        registerMdcKey(registry, MultihopKeys.CTX_SUB_QUERY_COUNT);
        registerMdcKey(registry, MultihopKeys.CTX_PRE_FUSION_COUNT);
        registerMdcKey(registry, MultihopKeys.CTX_POST_FUSION_COUNT);
    }

    private static void registerMdcKey(ContextRegistry registry, String key) {
        registry.registerThreadLocalAccessor(
                key, () -> MDC.get(key), value -> MDC.put(key, value), () -> MDC.remove(key));
    }
}
