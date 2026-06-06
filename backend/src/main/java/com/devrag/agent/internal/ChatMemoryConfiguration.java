package com.devrag.agent.internal;

import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * REST conversation memory (ADR-015 D7.7, ADR-016). The advisor is added per call by {@code
 * RagService} <em>only when an {@code X-Session-Id} is present</em> — not baked into any ChatClient,
 * because {@code MessageChatMemoryAdvisor} requires a non-null {@code CONVERSATION_ID} and would
 * otherwise fail every session-less request. MCP never supplies a session id, so it is always
 * stateless (invariant #1, ADR-012).
 *
 * <p>Repository is profile-gated (ADR-016): {@code cloud} uses {@code RedisChatMemoryRepository}
 * from {@code RedisChatMemoryAutoConfiguration} (durable, survives scale-to-zero); every other
 * profile uses the in-memory repo below. The Redis autoconfig is hard-excluded off {@code cloud}
 * (base {@code application.yml} {@code spring.autoconfigure.exclude}) so the two repos never
 * coexist. {@code chatMemory} + the advisor depend only on the {@code ChatMemoryRepository}
 * interface — that interface is the seam, so they stay profile-agnostic.
 *
 * <p>The explicit repository bean replaces Spring AI's {@code ChatMemoryAutoConfiguration} default
 * ({@code @ConditionalOnMissingBean}), so the {@code app.chat.memory.window} cap is honoured rather
 * than the framework default.
 */
@Configuration
class ChatMemoryConfiguration {

    /**
     * Memory must run after the Day-5 classifier ({@code order -100}, which resolves {@code topK})
     * and before RAA ({@code order 0}, which retrieves): the conversation history should expand the
     * query before retrieval, but the routing decision doesn't depend on memory (ADR-015 D7.7).
     */
    private static final int MEMORY_ADVISOR_ORDER = -50;

    /**
     * In-memory repo for every profile except {@code cloud}. On {@code cloud} this backs off and
     * {@code RedisChatMemoryAutoConfiguration} supplies the durable {@code RedisChatMemoryRepository}
     * (ADR-016). Cloud Run scale-to-zero loses in-memory history by design (ADR-004 Day-7
     * amendment); the durable repo is the cloud-only reversal.
     */
    @Bean
    @Profile("!cloud")
    ChatMemoryRepository chatMemoryRepository() {
        return new InMemoryChatMemoryRepository();
    }

    @Bean
    ChatMemory chatMemory(ChatMemoryRepository repository, ChatMemoryProperties properties) {
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(repository)
                .maxMessages(properties.window())
                .build();
    }

    @Bean
    MessageChatMemoryAdvisor messageChatMemoryAdvisor(ChatMemory chatMemory) {
        return MessageChatMemoryAdvisor.builder(chatMemory).order(MEMORY_ADVISOR_ORDER).build();
    }
}
