package com.devrag.agent.internal;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Shared multi-hop infrastructure beans (ADR-014). */
@Configuration
class MultihopConfiguration {

    /**
     * Virtual-thread executor shared by both fan-out sites (router+decomposer classify, sub-query
     * retrieval) — tasks are I/O-bound LLM/vector calls. {@code destroyMethod = "shutdown"} is the
     * graceful drain (lets in-flight retrievals finish); deliberately not {@code shutdownNow()}.
     */
    @Bean(destroyMethod = "shutdown")
    ExecutorService multihopExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
