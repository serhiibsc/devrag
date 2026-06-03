package com.devrag.agent.internal;

import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Named {@link ChatClient} beans, both built from the single Anthropic {@code ChatModel} (no memory
 * advisor on either):
 *
 * <ul>
 *   <li>{@code mcpStateless} — for MCP tools, which must be pure functions of their arguments
 *       (invariants #1/#16, ADR-012). RAA is deliberately not baked in: {@code RagService} applies
 *       it per call, so doing it here would double-apply.
 *   <li>{@code classifier} — Haiku for the router + decomposer; cheap so it doesn't contend with
 *       the main Sonnet answer model.
 * </ul>
 */
@Configuration
class ChatClientConfiguration {

    private static final String CLASSIFIER_MODEL = "claude-haiku-4-5-20251001";

    @Bean
    @Qualifier("mcpStateless") ChatClient mcpStatelessChatClient(ChatClient.Builder builder) {
        return builder.build();
    }

    @Bean
    @Qualifier("classifier") ChatClient classifierChatClient(ChatClient.Builder builder) {
        // M8: defaultOptions takes a ChatOptions.Builder (consumed late), not a built ChatOptions.
        return builder.defaultOptions(AnthropicChatOptions.builder().model(CLASSIFIER_MODEL))
                .build();
    }
}
