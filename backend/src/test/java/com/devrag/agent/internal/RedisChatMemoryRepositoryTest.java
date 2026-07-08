package com.devrag.agent.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.memory.repository.redis.RedisChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.model.chat.memory.redis.autoconfigure.RedisChatMemoryAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Proves the durable chat-memory path (ADR-016, D8.5) end-to-end against a real RediSearch-capable
 * Redis: the {@code cloud}-profile autoconfig wires a {@code RedisChatMemoryRepository} from the
 * {@code spring.ai.chat.memory.redis.*} prefix (host/port — confirms the M8 prefix is correct, not
 * {@code …repository.redis}), and the dual eviction (count window + Redis TTL) both apply.
 *
 * <p>The container is {@code redis-stack-server} (not vanilla redis) because {@code
 * RedisChatMemoryRepository} uses {@code FT.*} RediSearch index commands. Wiring is via {@code
 * ApplicationContextRunner} property injection into the AI prefix — {@code @ServiceConnection} does
 * NOT apply here, as the autoconfig builds {@code JedisPooled(host, port)} from its own prefix and
 * never reads {@code RedisConnectionDetails}/{@code spring.data.redis.*}.
 */
@Testcontainers
class RedisChatMemoryRepositoryTest {

    // @Container hands the lifecycle to the Testcontainers extension — the IDE's resource-leak
    // analysis can't see that, hence the suppression.
    @SuppressWarnings("resource")
    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis/redis-stack-server:latest"))
                    .withExposedPorts(6379);

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    .withConfiguration(
                            AutoConfigurations.of(RedisChatMemoryAutoConfiguration.class))
                    .withPropertyValues(
                            "spring.ai.chat.memory.redis.host=" + REDIS.getHost(),
                            "spring.ai.chat.memory.redis.port=" + REDIS.getMappedPort(6379),
                            "spring.ai.chat.memory.redis.initialize-schema=true");

    @Test
    void autoconfigWiresRedisRepositoryAndRoundTrips() {
        runner.run(
                ctx -> {
                    var repo = ctx.getBean(ChatMemoryRepository.class);
                    assertThat(repo).isInstanceOf(RedisChatMemoryRepository.class);

                    var conv = "roundtrip-1";
                    repo.saveAll(
                            conv,
                            List.of(
                                    new UserMessage("what is quarkus?"),
                                    new AssistantMessage("a framework")));

                    var stored = repo.findByConversationId(conv);
                    assertThat(stored)
                            .extracting(Message::getText)
                            .containsExactly("what is quarkus?", "a framework");

                    // findConversationIds queries the RediSearch index — allow for indexing lag.
                    await().atMost(Duration.ofSeconds(10))
                            .untilAsserted(
                                    () -> assertThat(repo.findConversationIds()).contains(conv));
                });
    }

    @Test
    void messageWindowCapsHistoryOverRedis() {
        runner.run(
                ctx -> {
                    var repo = ctx.getBean(ChatMemoryRepository.class);
                    var memory =
                            MessageWindowChatMemory.builder()
                                    .chatMemoryRepository(repo)
                                    .maxMessages(4)
                                    .build();

                    var conv = "window-1";
                    memory.add(
                            conv,
                            List.of(
                                    new UserMessage("m1"),
                                    new AssistantMessage("m2"),
                                    new UserMessage("m3"),
                                    new AssistantMessage("m4"),
                                    new UserMessage("m5"),
                                    new AssistantMessage("m6")));

                    // Window keeps the most recent 4; oldest two evicted (count cap).
                    assertThat(memory.get(conv))
                            .extracting(Message::getText)
                            .containsExactly("m3", "m4", "m5", "m6");
                });
    }

    @Test
    void timeToLiveEvictsHistory() {
        runner.withPropertyValues("spring.ai.chat.memory.redis.time-to-live=2s")
                .run(
                        ctx -> {
                            var repo = ctx.getBean(ChatMemoryRepository.class);
                            var conv = "ttl-1";
                            repo.saveAll(conv, List.of(new UserMessage("ephemeral")));
                            assertThat(repo.findByConversationId(conv)).isNotEmpty();

                            await().atMost(Duration.ofSeconds(15))
                                    .pollInterval(Duration.ofMillis(500))
                                    .until(() -> repo.findByConversationId(conv).isEmpty());
                        });
    }

    @Test
    void deleteRemovesConversation() {
        runner.run(
                ctx -> {
                    var repo = ctx.getBean(ChatMemoryRepository.class);
                    var conv = "delete-1";
                    repo.saveAll(conv, List.of(new UserMessage("temp")));
                    assertThat(repo.findByConversationId(conv)).isNotEmpty();

                    repo.deleteByConversationId(conv);

                    assertThat(repo.findByConversationId(conv)).isEmpty();
                });
    }
}
