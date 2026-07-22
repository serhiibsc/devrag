package com.devrag.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Routes Spring MVC async handling — the SSE streaming endpoint's {@code Flux} return — through a
 * virtual-thread executor instead of MVC's default {@code SimpleAsyncTaskExecutor} (which warns
 * it's "not suitable for production use under load").
 *
 * <p>A dedicated executor (not Boot's {@code applicationTaskExecutor}) because that bean backs off
 * here — the app's custom multi-hop {@code Executor} trips {@code TaskExecutionAutoConfiguration}'s
 * {@code @ConditionalOnMissingBean(Executor.class)}. Virtual threads suit SSE: each stream holds
 * its thread for the connection's lifetime.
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
