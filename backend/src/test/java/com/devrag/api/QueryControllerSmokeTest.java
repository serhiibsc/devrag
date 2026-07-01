package com.devrag.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.qdrant.QdrantContainer;

@SpringBootTest(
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
            // Day-5 router + Day-6 multi-hop + condense-question off in the smoke test: keeps the
            // canned ChatModel mock to exactly one call per request (no classifier/decomposer/
            // contextualizer Haiku calls), so the memory test can capture and assert the answer
            // prompts deterministically. Each has dedicated unit tests.
            "app.rag.router.enabled=false",
            "app.rag.multihop.enabled=false",
            "app.rag.contextualize.enabled=false",
        })
@AutoConfigureMockMvc
@Testcontainers
@Import(QueryControllerSmokeTest.StubEmbeddingConfig.class)
class QueryControllerSmokeTest {

    private static final int EMBEDDING_DIM = 1536;

    @Container static QdrantContainer qdrant = new QdrantContainer("qdrant/qdrant:v1.13.0");

    @DynamicPropertySource
    static void qdrantProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.vectorstore.qdrant.host", qdrant::getHost);
        registry.add("spring.ai.vectorstore.qdrant.port", () -> qdrant.getMappedPort(6334));
        registry.add("spring.ai.vectorstore.qdrant.use-tls", () -> false);
        registry.add("spring.ai.vectorstore.qdrant.collection-name", () -> "devrag_smoke_test");
        registry.add("spring.ai.vectorstore.qdrant.initialize-schema", () -> true);
    }

    @Autowired MockMvc mockMvc;

    @Autowired VectorStore vectorStore;

    @MockitoBean ChatModel chatModel;

    /**
     * Hand-rolled EmbeddingModel stub. @MockitoBean cannot be used here because
     * QdrantVectorStoreAutoConfiguration calls EmbeddingModel.dimensions() at bean-creation time
     * (before @BeforeEach stubbing runs); Mockito mocks return 0 then, which fails Qdrant
     * collection creation ("vectors_config.config.size: value 0 invalid").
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
    }

    private static float[] zeroVector() {
        float[] v = new float[EMBEDDING_DIM];
        v[0] = 1.0f;
        return v;
    }

    @Test
    void smokeTest_returnsValidQueryResponse() throws Exception {
        vectorStore.add(
                List.of(
                        new Document(
                                "Quarkus HTTP SSL config: use quarkus.http.ssl.certificate.key-store-file.",
                                Map.of(
                                        "title", "HTTP Guide",
                                        "file_path", "quarkus-http.adoc",
                                        "source",
                                                "https://github.com/quarkusio/quarkus/blob/3.36.0/quarkus-http.adoc",
                                        "quarkus_ref", "3.36.0",
                                        "chunk_index", 0)),
                        new Document(
                                "Quarkus RESTEasy Reactive provides JAX-RS support.",
                                Map.of(
                                        "title", "REST Guide",
                                        "file_path", "quarkus-rest.adoc",
                                        "source",
                                                "https://github.com/quarkusio/quarkus/blob/3.36.0/quarkus-rest.adoc",
                                        "quarkus_ref", "3.36.0",
                                        "chunk_index", 0)),
                        new Document(
                                "Quarkus uses Vert.x under the hood for I/O.",
                                Map.of(
                                        "title", "Architecture",
                                        "file_path", "quarkus-architecture.adoc",
                                        "source",
                                                "https://github.com/quarkusio/quarkus/blob/3.36.0/quarkus-architecture.adoc",
                                        "quarkus_ref", "3.36.0",
                                        "chunk_index", 0))));

        String cannedJson =
                "{\"answer\":\"Use quarkus.http.ssl-* properties.\",\"citedSourceIndices\":[1]}";
        // ChatClient internally calls ChatModel.getOptions().mutate() (renamed from
        // getDefaultOptions() in Spring AI 2.0 RC) — Mockito default null would NPE; stub real
        // (empty) options.
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(new Generation(new AssistantMessage(cannedJson)))));

        mockMvc.perform(
                        post("/api/query")
                                .contentType(MediaType.APPLICATION_JSON)
                                .header("X-Correlation-Id", "smoke-tc-1")
                                .content("{\"query\":\"How do I configure HTTPS in Quarkus?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queryId").value("smoke-tc-1"))
                .andExpect(jsonPath("$.answer").isNotEmpty())
                .andExpect(jsonPath("$.citations").isArray())
                .andExpect(jsonPath("$.metadata.chunksRetrieved").isNumber())
                .andExpect(jsonPath("$.metadata.quarkusRef").value("3.36.0"));
    }

    /**
     * End-to-end memory smoke (ADR-015 D7.7): two sequential {@code /api/query} requests carrying
     * the same {@code X-Session-Id} share a conversation. Exercises the whole plumbing — header →
     * {@code withSessionId} → per-call {@code MessageChatMemoryAdvisor} + {@code CONVERSATION_ID} →
     * {@code InMemoryChatMemoryRepository} — by asserting the second prompt sent to the model
     * contains the first turn's question and answer. Router + multi-hop are off (class properties),
     * so exactly one model call fires per request.
     */
    @Test
    void memory_sameSession_secondRequestSeesFirstExchange() throws Exception {
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        chatResponse(
                                "{\"answer\":\"Configure SSL via the key-store properties.\","
                                        + "\"citedSourceIndices\":[]}"),
                        chatResponse(
                                "{\"answer\":\"Yes, the same key-store applies.\","
                                        + "\"citedSourceIndices\":[]}"));

        String sessionId = "mem-smoke-1";
        perform(sessionId, "How do I configure SSL in Quarkus?");
        perform(sessionId, "Does that also cover TLS?");

        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(2)).call(prompts.capture());

        String secondPrompt = promptText(prompts.getAllValues().get(1));
        assertThat(secondPrompt)
                .as("second prompt should carry the first turn from memory")
                .contains("How do I configure SSL in Quarkus?")
                .contains("Configure SSL via the key-store properties.")
                .contains("Does that also cover TLS?");
    }

    private void perform(String sessionId, String query) throws Exception {
        mockMvc.perform(
                        post("/api/query")
                                .contentType(MediaType.APPLICATION_JSON)
                                .header("X-Session-Id", sessionId)
                                .content("{\"query\":\"" + query + "\"}"))
                .andExpect(status().isOk());
    }

    private static ChatResponse chatResponse(String content) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
    }

    private static String promptText(Prompt prompt) {
        return prompt.getInstructions().stream()
                .map(Message::getText)
                .reduce("", (a, b) -> a + "\n" + b);
    }
}
