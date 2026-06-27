package com.devrag.agent.internal;

import java.net.URI;
import java.time.Duration;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.memory.repository.redis.RedisChatMemoryRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import redis.clients.jedis.RedisClient;

/**
 * REST conversation memory. The advisor is added per call by {@code RagService} <em>only when an
 * {@code X-Session-Id} is present</em> — not baked into any ChatClient, because {@code
 * MessageChatMemoryAdvisor} requires a non-null {@code CONVERSATION_ID} and would otherwise fail
 * every session-less request. MCP never supplies a session id, so it is always stateless.
 *
 * <p>The {@code ChatMemoryRepository} is profile-gated; a single {@code ChatMemory} sits over the
 * interface (the seam), so the advisor stays profile-agnostic. {@code cloud} builds the durable
 * {@code RedisChatMemoryRepository} <em>explicitly</em>: {@code RedisChatMemoryAutoConfiguration}
 * is excluded (base {@code application.yml}) and cannot be used here anyway — its repository bean
 * is {@code @ConditionalOnMissingBean(ChatMemory)}, so our {@code ChatMemory} below would make it
 * back off, leaving the repo unsatisfiable. Constructing it ourselves from the {@code
 * spring.data.redis.*} connection (the same source the actuator Redis health indicator uses) keeps
 * one source of truth. Every non-{@code cloud} profile uses {@code InMemoryChatMemoryRepository}.
 */
@Configuration
class ChatMemoryConfiguration {

    /**
     * Jedis {@code RedisClient} for the cloud chat-memory store, built from {@code
     * spring.data.redis.*} ({@link DataRedisProperties}) — the same connection config the actuator
     * Redis health indicator reads, so health and chat memory never diverge. Prefers a full {@code
     * spring.data.redis.url} (a {@code rediss://user:pass@host:port} URL carries TLS + auth); falls
     * back to discrete host/port (+ optional auth) for the local redis-stack.
     */
    @Bean
    @Profile("cloud")
    RedisClient chatMemoryRedisClient(DataRedisProperties props) {
        var url = props.getUrl();
        if (url != null && !url.isBlank()) {
            return RedisClient.create(URI.create(url));
        }
        if (props.getPassword() != null) {
            return RedisClient.create(
                    props.getHost(), props.getPort(), props.getUsername(), props.getPassword());
        }
        return RedisClient.create(props.getHost(), props.getPort());
    }

    @Bean
    @Profile("cloud")
    RedisChatMemoryRepository chatMemoryRepository(
            RedisClient redisClient, @Value("${app.chat.memory.ttl:PT24H}") Duration ttl) {
        return RedisChatMemoryRepository.builder()
                .jedisClient(redisClient)
                .initializeSchema(true)
                .timeToLive(ttl)
                .build();
    }

    @Bean
    @Profile("!cloud")
    ChatMemoryRepository chatMemoryRepositoryLocal() {
        return new InMemoryChatMemoryRepository();
    }

    /**
     * Message-count window (durable) wrapped in a token-budget cap (#6): the window bounds how many
     * turns persist; {@code TokenBudgetChatMemory} bounds how many TOKENS of that history are
     * loaded into a prompt, so long turns can't blow the context window / cost ceiling.
     */
    @Bean
    ChatMemory chatMemory(
            ChatMemoryRepository repository,
            @Value("${app.chat.memory.window:20}") int window,
            @Value("${app.chat.memory.max-tokens:6000}") int maxTokens) {
        var windowed =
                MessageWindowChatMemory.builder()
                        .chatMemoryRepository(repository)
                        .maxMessages(window)
                        .build();
        return new TokenBudgetChatMemory(windowed, maxTokens);
    }

    @Bean
    MessageChatMemoryAdvisor messageChatMemoryAdvisor(ChatMemory chatMemory) {
        return MessageChatMemoryAdvisor.builder(chatMemory).order(AdvisorOrders.MEMORY).build();
    }
}
