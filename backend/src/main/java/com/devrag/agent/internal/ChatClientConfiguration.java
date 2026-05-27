package com.devrag.agent.internal;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Declares the stateless {@link ChatClient} that MCP tools inject.
 *
 * <p>Architectural invariants #1 and #16 (ADR-012 D12.2): MCP tools are pure functions of their
 * arguments — the MCP host (Claude) owns the conversation, so the tool-facing client must never
 * carry a {@code MessageChatMemoryAdvisor}. This bean is the durable injection contract that
 * enforces that: tools select it by {@code @Qualifier("mcpStateless")}.
 *
 * <p>RAA is deliberately <em>not</em> baked in as a default advisor. {@code RagService} applies
 * {@code RetrievalAugmentationAdvisor} per call; Step-4's {@code answer_question} tool reuses that
 * same flow with this client, so baking RAA here would apply it twice.
 *
 * <p>The REST path's client (built inline by {@code RagService} from the auto-configured {@link
 * ChatClient.Builder}) is unaffected. When REST conversational memory lands (ADR-004), the memory
 * advisor attaches there — never to this bean.
 */
@Configuration
class ChatClientConfiguration {

    @Bean
    @Qualifier("mcpStateless") ChatClient mcpStatelessChatClient(ChatClient.Builder builder) {
        // No MessageChatMemoryAdvisor — see class javadoc.
        return builder.build();
    }
}
