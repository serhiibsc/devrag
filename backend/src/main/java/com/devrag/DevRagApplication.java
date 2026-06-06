package com.devrag;

import static com.devrag.common.Mdc.CORRELATION_ID;
import static com.devrag.common.Mdc.SESSION_ID;
import static com.devrag.common.Mdc.STREAMING;

import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import io.micrometer.context.ContextRegistry;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import reactor.core.publisher.Hooks;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DevRagApplication {

    public static void main(String[] args) {
        // Make Reactor automatically carry registered ThreadLocals across thread boundaries.
        // Required because RetrievalAugmentationAdvisor runs DocumentRetriever on its own
        // ai-advisor-N TaskExecutor; without this, MDC.get(Mdc.CORRELATION_ID) returns null inside
        // QdrantRetrievalService. Also unblocks Day 4 SSE streaming + future parallel agent calls.
        Hooks.enableAutomaticContextPropagation();
        ContextRegistry registry = ContextRegistry.getInstance();
        registerMdcKey(registry, CORRELATION_ID);
        // Day-5 router enrichment: routing.{topK,label,source} ride the same Reactor seam so the
        // log line emitted on the ai-advisor-N retrieval thread carries the routing decision too.
        registerMdcKey(registry, RoutingKeys.CTX_TOP_K);
        registerMdcKey(registry, RoutingKeys.CTX_LABEL);
        registerMdcKey(registry, RoutingKeys.CTX_SOURCE);
        // Day-6 multi-hop enrichment: same Reactor seam carries multihop.* onto the ai-advisor-N
        // retrieval thread so the fan-out/fusion log lines and the dev-pattern mh= field resolve.
        registerMdcKey(registry, MultihopKeys.CTX_ENABLED);
        registerMdcKey(registry, MultihopKeys.CTX_SUB_QUERY_COUNT);
        registerMdcKey(registry, MultihopKeys.CTX_PRE_FUSION_COUNT);
        registerMdcKey(registry, MultihopKeys.CTX_POST_FUSION_COUNT);
        // Day-7 streaming/session enrichment: session.id + streaming ride the same Reactor seam so
        // they resolve on the SSE Flux threads (boundedElastic/ai-advisor-N), not just the servlet
        // thread where the controller sets them.
        registerMdcKey(registry, SESSION_ID);
        registerMdcKey(registry, STREAMING);

        SpringApplication.run(DevRagApplication.class, args);
    }

    private static void registerMdcKey(ContextRegistry registry, String key) {
        registry.registerThreadLocalAccessor(
                key, () -> MDC.get(key), value -> MDC.put(key, value), () -> MDC.remove(key));
    }
}
