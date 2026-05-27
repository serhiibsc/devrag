package com.devrag.agent.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.BeanFactoryAnnotationUtils;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Verifies the MCP-tool wiring contract: the {@code @Qualifier("mcpStateless")} ChatClient bean is
 * present and resolves by qualifier, alongside the auto-configured {@link ChatClient.Builder} used
 * by the REST path. Uses {@link ApplicationContextRunner} with a mocked builder so no LLM, Qdrant,
 * or embedding backend is required.
 */
class ChatClientConfigurationTest {

    @Test
    void mcpStatelessBean_andDefaultBuilder_bothResolve() {
        ChatClient statelessClient = mock(ChatClient.class);
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        when(builder.build()).thenReturn(statelessClient);

        new ApplicationContextRunner()
                // Stand in for Spring AI's auto-configured ChatClient.Builder (the REST path).
                .withBean(ChatClient.Builder.class, () -> builder)
                .withUserConfiguration(ChatClientConfiguration.class)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();

                            // Default builder bean exists (the REST path still uses it).
                            assertThat(context).hasSingleBean(ChatClient.Builder.class);

                            // The mcpStateless ChatClient resolves specifically by its qualifier.
                            ChatClient resolved =
                                    BeanFactoryAnnotationUtils.qualifiedBeanOfType(
                                            context.getBeanFactory(),
                                            ChatClient.class,
                                            "mcpStateless");
                            assertThat(resolved).isSameAs(statelessClient);
                        });
    }
}
