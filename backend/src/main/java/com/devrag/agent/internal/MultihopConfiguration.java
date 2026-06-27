package com.devrag.agent.internal;

import java.util.concurrent.ExecutorService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Shared multi-hop infrastructure beans */
@Configuration
class MultihopConfiguration {

    /**
     * Virtual-thread executor shared by both fan-out sites (router+decomposer classify, sub-query
     * retrieval) — tasks are I/O-bound LLM/vector calls. Concurrency is capped (bulkhead, #17) so a
     * request spike × fan-out cannot create thousands of simultaneous external calls; submission
     * stays cheap (one parked virtual thread per queued task). {@code destroyMethod = "shutdown"}
     * is the graceful drain (lets in-flight retrievals finish); deliberately not {@code
     * shutdownNow()}.
     */
    @Bean(destroyMethod = "shutdown")
    ExecutorService multihopExecutor(
            @Value("${app.rag.multihop.max-concurrency:32}") int maxConcurrency) {
        return new BoundedVirtualThreadExecutor(maxConcurrency);
    }
}
