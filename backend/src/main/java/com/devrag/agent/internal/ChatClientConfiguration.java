package com.devrag.agent.internal;

import com.devrag.common.LlmModels;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Named {@link ChatClient} beans built from the single Anthropic {@code ChatModel}:
 *
 * <ul>
 *   <li>default ({@code @Primary}) — the REST-path client {@code QueryController} passes into
 *       {@link com.devrag.agent.RagService#answer}. No advisors are baked in: {@code RagService}
 *       composes the chain per call (classification → memory → RAA). The memory advisor is added
 *       per request <em>only when an {@code X-Session-Id} is present</em> — baking it in here would
 *       make every session-less request fail (the advisor requires a non-null {@code
 *       CONVERSATION_ID}).
 *   <li>{@code mcpStateless} — for MCP tools, which must be pure functions of their arguments. MCP
 *       never supplies a session id, so no memory ever applies.
 *   <li>{@code classifier} — Haiku for the router + decomposer; cheap so it doesn't contend with
 *       the main Sonnet answer model.
 * </ul>
 */
@Configuration
class ChatClientConfiguration {

    private static final String CLASSIFIER_MODEL = LlmModels.HAIKU;

    @Bean
    @Primary
    ChatClient defaultChatClient(ChatClient.Builder builder) {
        return builder.build();
    }

    @Bean
    ChatClient mcpStateless(ChatClient.Builder builder) {
        // Intentionally identical to defaultChatClient: a SEPARATE bean purely to give MCP tools a
        // contractually-distinct injection point. McpToolArchitectureTest (ArchUnit) fails the
        // build
        // if any com.devrag.api.mcp constructor injects a ChatClient without
        // @Qualifier("mcpStateless"). Do not merge the two beans.
        return builder.build();
    }

    @Bean
    ChatClient classifier(ChatClient.Builder builder) {
        return builder.defaultOptions(AnthropicChatOptions.builder().model(CLASSIFIER_MODEL))
                .build();
    }
}
