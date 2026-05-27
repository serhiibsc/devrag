package com.devrag;

import static com.devrag.common.Mdc.CORRELATION_ID;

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
        ContextRegistry.getInstance()
                .registerThreadLocalAccessor(
                        CORRELATION_ID,
                        () -> MDC.get(CORRELATION_ID),
                        value -> MDC.put(CORRELATION_ID, value),
                        () -> MDC.remove(CORRELATION_ID));

        SpringApplication.run(DevRagApplication.class, args);
    }
}
