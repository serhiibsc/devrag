package com.devrag.agent.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.annotation.BeanFactoryAnnotationUtils;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Verifies the agent-module ChatClient wiring contract: both qualified beans (
 * {@code @Qualifier("mcpStateless")} for MCP tools, {@code @Qualifier("classifier")} for the Day-5
 * router) resolve by qualifier alongside the auto-configured {@link ChatClient.Builder} used by the
 * REST path. Uses {@link ApplicationContextRunner} with a mocked builder so no LLM, Qdrant, or
 * embedding backend is required.
 */
class ChatClientConfigurationTest {

    @Test
    void mcpStatelessBean_classifierBean_andDefaultBuilder_allResolve() {
        ChatClient client = mock(ChatClient.class);
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        // All beans terminate in .build(); the classifier path also goes through
        // .defaultOptions(...)
        // — stub the fluent returns so the chains hold. No advisor is baked into any client bean
        // (RagService composes the advisor chain per call), so no defaultAdvisors stub is needed.
        when(builder.defaultOptions(any(ChatOptions.Builder.class))).thenReturn(builder);
        when(builder.build()).thenReturn(client);

        new ApplicationContextRunner()
                .withBean(ChatClient.Builder.class, () -> builder)
                .withUserConfiguration(ChatClientConfiguration.class)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).hasSingleBean(ChatClient.Builder.class);

                            // mcpStateless resolves by qualifier (invariant #16 contract).
                            assertThat(
                                            BeanFactoryAnnotationUtils.qualifiedBeanOfType(
                                                    context.getBeanFactory(),
                                                    ChatClient.class,
                                                    "mcpStateless"))
                                    .isSameAs(client);

                            // classifier resolves by qualifier (Day-5 router).
                            assertThat(
                                            BeanFactoryAnnotationUtils.qualifiedBeanOfType(
                                                    context.getBeanFactory(),
                                                    ChatClient.class,
                                                    "classifier"))
                                    .isSameAs(client);
                        });
    }
}
