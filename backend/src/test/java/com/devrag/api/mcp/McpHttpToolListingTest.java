package com.devrag.api.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.qdrant.QdrantContainer;

/**
 * Boots the app under the {@code mcp-http} profile and exercises the real Streamable HTTP MCP
 * endpoint end to end: {@code initialize} (capturing the session id), then {@code tools/list}.
 * Asserts both tools — {@code answer_question} (starter {@code @McpTool}) and {@code search_docs}
 * (bare-SDK registrar) — are exposed by the single auto-configured server.
 *
 * <p>stdio is intentionally not integration-tested (too brittle for CI); covered manually (Step 8).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.autoconfigure.exclude="
                    + "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration,"
                    + "org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration,"
                    + "org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration,"
                    + "org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration,"
                    + "org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration,"
                    + "org.springframework.ai.model.ollama.autoconfigure.OllamaApiAutoConfiguration,"
                    + "org.springframework.ai.model.chat.memory.redis.autoconfigure.RedisChatMemoryAutoConfiguration",
            "spring.ai.anthropic.api-key=test-key",
            "ingest.embed-guard.enabled=false",
        })
@ActiveProfiles("mcp-http")
@Testcontainers
@Import(McpHttpToolListingTest.StubEmbeddingConfig.class)
class McpHttpToolListingTest {

    private static final int EMBEDDING_DIM = 1536;
    private static final Pattern NAME = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"");

    @Container static QdrantContainer qdrant = new QdrantContainer("qdrant/qdrant:v1.13.0");

    @DynamicPropertySource
    static void qdrantProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.vectorstore.qdrant.host", qdrant::getHost);
        registry.add("spring.ai.vectorstore.qdrant.port", () -> qdrant.getMappedPort(6334));
        registry.add("spring.ai.vectorstore.qdrant.use-tls", () -> false);
        registry.add("spring.ai.vectorstore.qdrant.collection-name", () -> "devrag_mcp_test");
        registry.add("spring.ai.vectorstore.qdrant.initialize-schema", () -> true);
    }

    @LocalServerPort int port;

    // ChatClient.Builder needs a ChatModel; the tools are never invoked here, so a mock suffices.
    @MockitoBean ChatModel chatModel;

    @Test
    void listsBothTools() throws Exception {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        URI endpoint = URI.create("http://localhost:" + port + "/mcp");

        HttpResponse<String> init =
                http.send(
                        mcpRequest(
                                endpoint,
                                null,
                                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
                                        + "\"params\":{\"protocolVersion\":\"2025-06-18\","
                                        + "\"capabilities\":{},\"clientInfo\":{\"name\":\"junit\","
                                        + "\"version\":\"1\"}}}"),
                        HttpResponse.BodyHandlers.ofString());

        assertThat(init.statusCode()).isEqualTo(200);
        String sessionId =
                init.headers()
                        .firstValue("mcp-session-id")
                        .orElseThrow(() -> new AssertionError("no Mcp-Session-Id header"));

        HttpResponse<String> list =
                http.send(
                        mcpRequest(
                                endpoint,
                                sessionId,
                                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"),
                        HttpResponse.BodyHandlers.ofString());

        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(toolNames(list.body())).contains("answer_question", "search_docs");
    }

    private static HttpRequest mcpRequest(URI endpoint, String sessionId, String body) {
        HttpRequest.Builder b =
                HttpRequest.newBuilder(endpoint)
                        .timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .POST(HttpRequest.BodyPublishers.ofString(body));
        if (sessionId != null) {
            b.header("Mcp-Session-Id", sessionId);
        }
        return b.build();
    }

    /**
     * Extracts tool names from the (SSE-framed) tools/list response. Each tool object carries both
     * {@code "name"} and {@code "title"} equal to the tool name, so matching {@code "name":"..."}
     * yields exactly the registered tool names — not text from descriptions.
     */
    private static Set<String> toolNames(String sseBody) {
        Set<String> names = new LinkedHashSet<>();
        Matcher m = NAME.matcher(sseBody);
        while (m.find()) {
            names.add(m.group(1));
        }
        return names;
    }

    /**
     * Real (non-Mockito) EmbeddingModel stub: QdrantVectorStoreAutoConfiguration calls {@code
     * dimensions()} at bean-creation time, before any @BeforeEach stubbing, so a Mockito mock would
     * report 0 and fail collection creation.
     */
    @TestConfiguration
    static class StubEmbeddingConfig {
        @Bean
        @Primary
        EmbeddingModel embeddingModel() {
            return new EmbeddingModel() {
                @Override
                public int dimensions() {
                    return EMBEDDING_DIM;
                }

                @Override
                public float[] embed(Document document) {
                    return zeroVector();
                }

                @Override
                public EmbeddingResponse call(EmbeddingRequest request) {
                    var embeddings =
                            request.getInstructions().stream()
                                    .map(t -> new Embedding(zeroVector(), 0))
                                    .toList();
                    return new EmbeddingResponse(embeddings);
                }
            };
        }

        private static float[] zeroVector() {
            float[] v = new float[EMBEDDING_DIM];
            v[0] = 1.0f;
            return v;
        }
    }
}
