package com.devrag.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Routes Spring MVC async request handling — the SSE streaming endpoint's {@code Flux} return
 * (ADR-015 D7.1) — through a virtual-thread executor instead of MVC's internal default {@code
 * SimpleAsyncTaskExecutor}, which logs that it is "not suitable for production use under load".
 *
 * <p>A dedicated executor (rather than Boot's {@code applicationTaskExecutor}) is used because that
 * bean backs off here — the app already defines a custom {@code Executor} (multi-hop fan-out),
 * which trips {@code TaskExecutionAutoConfiguration}'s
 * {@code @ConditionalOnMissingBean(Executor.class)}. Virtual threads suit SSE: each stream holds
 * its thread for the connection's lifetime, and unbounded virtual threads make that cheap.
 */
@Configuration
class WebMvcAsyncConfig implements WebMvcConfigurer {

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        var executor = new SimpleAsyncTaskExecutor("mvc-async-");
        executor.setVirtualThreads(true);
        configurer.setTaskExecutor(executor);
    }
}
