package com.devrag.ingestion.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.devrag.ingestion.CorpusSource;
import com.devrag.ingestion.RawCorpusDocument;
import io.qdrant.client.PointIdFactory;
import io.qdrant.client.QdrantClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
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
import org.testcontainers.redpanda.RedpandaContainer;

/**
 * Async-path happy path end-to-end against real infra (Qdrant + Redpanda). Activates {@code
 * produce,consume} so the full pipeline is live, then drives the real {@link ChunkProducer}:
 * publish one fixed chunk → {@code quarkus.docs.chunks} → {@link ChunkConsumer} → {@link
 * com.devrag.ingestion.ChunkProcessor} → embed → {@code VectorStore.add} → Qdrant. Asserts the
 * point lands by its deterministic {@code chunk_id} (the Qdrant point id, ADR-008).
 *
 * <p>Kept hermetic + fast: an inert {@link CorpusSource} stub (selected via {@code
 * ingest.corpus=async-it}) neutralizes {@code IngestRunner} (no Quarkus clone on startup), a stub
 * {@link EmbeddingModel} avoids any embedding network call (it must return its dimension
 * synchronously — Qdrant schema init reads it at bean-creation, before any stubbing), and {@code
 * ChatModel} is mocked so the agent module wires without Anthropic. {@code @Tag( "integration")}
 * runs in the build by default and can be split into its own CI job later.
 */
@SpringBootTest(
        properties = {
            // Keep Kafka autoconfig (the point of the test); drop the model autoconfigs that would
            // otherwise reach OpenAI/Ollama, and re-list the Redis exclude (this property replaces,
            // not merges with, the application.yml exclude list).
            "spring.autoconfigure.exclude="
                    + "org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration,"
                    + "org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration,"
                    + "org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration,"
                    + "org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration,"
                    + "org.springframework.ai.model.ollama.autoconfigure.OllamaApiAutoConfiguration,"
                    + "org.springframework.ai.model.chat.memory.redis.autoconfigure.RedisChatMemoryAutoConfiguration",
            "spring.ai.anthropic.api-key=test-key",
            // Stub embedding dim is fixed, not collection-name-encoded; the guard would reject it.
            "ingest.embed-guard.enabled=false",
            // Select the inert stub CorpusSource below (not the real Quarkus loader → no repo
            // clone).
            "ingest.corpus=async-it",
        })
@ActiveProfiles({"produce", "consume"})
@Testcontainers
@Import(AsyncIngestionPipelineIntegrationTest.StubEmbeddingConfig.class)
@Tag("integration")
class AsyncIngestionPipelineIntegrationTest {

    private static final int EMBEDDING_DIM = 1536;
    private static final String COLLECTION = "devrag_async_it";

    private static final String FILE_PATH = "async-it.adoc";
    private static final String CHUNK_ID =
            UUID.nameUUIDFromBytes((FILE_PATH + ":0").getBytes(StandardCharsets.UTF_8)).toString();

    @Container static QdrantContainer qdrant = new QdrantContainer("qdrant/qdrant:v1.13.0");

    @Container
    static RedpandaContainer redpanda = new RedpandaContainer("redpandadata/redpanda:v26.1.9");

    @DynamicPropertySource
    static void infraProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.vectorstore.qdrant.host", qdrant::getHost);
        registry.add("spring.ai.vectorstore.qdrant.port", () -> qdrant.getMappedPort(6334));
        registry.add("spring.ai.vectorstore.qdrant.use-tls", () -> false);
        registry.add("spring.ai.vectorstore.qdrant.collection-name", () -> COLLECTION);
        registry.add("spring.ai.vectorstore.qdrant.initialize-schema", () -> true);
        registry.add("spring.kafka.bootstrap-servers", redpanda::getBootstrapServers);
    }

    @Autowired ChunkProducer chunkProducer;

    @Autowired QdrantClient qdrantClient;

    // Mocked: the agent module needs a ChatModel bean, but this test never exercises the chat path.
    @MockitoBean ChatModel chatModel;

    @Test
    void publishedChunkIsConsumedEmbeddedAndLandsInQdrant() {
        var doc =
                new Document(
                        CHUNK_ID,
                        "Quarkus Dev Services start backing containers automatically in dev mode.",
                        Map.of(
                                "file_path",
                                FILE_PATH,
                                "chunk_index",
                                0,
                                "title",
                                "Async IT",
                                "source",
                                "https://example.com/" + FILE_PATH,
                                "quarkus_ref",
                                "3.36.0",
                                "sensitivity",
                                "low"));

        chunkProducer.send(doc);

        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(500))
                .untilAsserted(
                        () -> {
                            var points =
                                    qdrantClient
                                            .retrieveAsync(
                                                    COLLECTION,
                                                    List.of(
                                                            PointIdFactory.id(
                                                                    UUID.fromString(CHUNK_ID))),
                                                    false,
                                                    false,
                                                    null)
                                            .get();
                            assertThat(points).isNotEmpty();
                        });
    }

    /**
     * Hand-rolled (non-Mockito) EmbeddingModel: QdrantVectorStoreAutoConfiguration calls {@code
     * dimensions()} at bean-creation time, before any {@code @BeforeEach} stubbing — a Mockito mock
     * would return 0 then and fail Qdrant collection creation. Mirrors QueryControllerSmokeTest.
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
                    return unitVector();
                }

                @Override
                public EmbeddingResponse call(EmbeddingRequest request) {
                    var embeddings =
                            request.getInstructions().stream()
                                    .map(t -> new Embedding(unitVector(), 0))
                                    .toList();
                    return new EmbeddingResponse(embeddings);
                }
            };
        }

        // Inert CorpusSource with a distinct id; paired with ingest.corpus=async-it so IngestRunner
        // selects THIS (empty load → nothing ingested) and never the real Quarkus loader (no
        // clone).
        // A @Bean, not @MockitoBean: its corpusId() must be non-null at bean-creation, when
        // IngestRunner's constructor runs CorpusSources.select (before any @BeforeEach stubbing).
        @Bean
        CorpusSource corpusSource() {
            return new CorpusSource() {
                @Override
                public String corpusId() {
                    return "async-it";
                }

                @Override
                public List<RawCorpusDocument> load() {
                    return List.of();
                }
            };
        }
    }

    private static float[] unitVector() {
        float[] v = new float[EMBEDDING_DIM];
        v[0] = 1.0f;
        return v;
    }
}
