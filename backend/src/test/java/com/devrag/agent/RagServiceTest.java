package com.devrag.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.devrag.agent.internal.CitationHydrator;
import com.devrag.agent.internal.PreRetrievalClassificationAdvisor;
import com.devrag.common.QueryRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.core.io.ClassPathResource;

@ExtendWith(MockitoExtension.class)
class RagServiceTest {

    @Mock ChatClient.Builder chatClientBuilder;
    @Mock ChatClient chatClient;
    @Mock ChatClient.ChatClientRequestSpec chatClientRequestSpec;
    @Mock ChatClient.CallResponseSpec callResponseSpec;
    @Mock RetrievalAugmentationAdvisor ragAdvisor;
    @Mock PreRetrievalClassificationAdvisor classificationAdvisor;

    CitationHydrator citationHydrator = new CitationHydrator();
    RagService ragService;

    @BeforeEach
    void setUp() {
        when(chatClientBuilder.build()).thenReturn(chatClient);
        ragService =
                new RagService(
                        chatClientBuilder,
                        ragAdvisor,
                        classificationAdvisor,
                        citationHydrator,
                        new ClassPathResource("prompts/rag-system.md"),
                        "claude-sonnet-4-6",
                        "3.36.0");
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void returnsQueryResponse_withCorrectShape() {
        MDC.put("correlationId", "test-corr-id");
        var doc =
                Document.builder()
                        .id("id-0")
                        .text("Quarkus config text")
                        .metadata(
                                Map.of(
                                        "title", "Config Guide",
                                        "file_path", "quarkus-config.adoc",
                                        "source",
                                                "https://github.com/quarkusio/quarkus/blob/3.36.0/quarkus-config.adoc",
                                        "quarkus_ref", "3.36.0"))
                        .score(0.9)
                        .build();

        stubChatClientChain(
                "{\"answer\":\"Use quarkus.http.ssl-* properties.\",\"citedSourceIndices\":[1]}",
                List.of(doc));

        var response = ragService.answer(new QueryRequest("How do I configure HTTPS?", null));

        assertThat(response.queryId()).isEqualTo("test-corr-id");
        assertThat(response.answer()).contains("quarkus.http.ssl");
        assertThat(response.citations()).hasSize(1);
        assertThat(response.citations().get(0).title()).isEqualTo("Config Guide");
        assertThat(response.metadata().chunksRetrieved()).isEqualTo(1);
        assertThat(response.metadata().quarkusRef()).isEqualTo("3.36.0");
        assertThat(response.metadata().retrievalMs()).isGreaterThanOrEqualTo(0);
        assertThat(response.metadata().llmMs()).isGreaterThanOrEqualTo(0);
        assertThat(response.metadata().warnings()).isEmpty();
    }

    @Test
    void parseFallback_whenLlmReturnsInvalidJson() {
        stubChatClientChain("NOT_JSON_AT_ALL", List.of());

        var response = ragService.answer(new QueryRequest("test", null));

        assertThat(response.answer()).isEqualTo("NOT_JSON_AT_ALL");
        assertThat(response.citations()).isEmpty();
        assertThat(response.metadata().warnings()).contains("structured-output-parse-failed");
    }

    @Test
    void multihopMetadata_presentWhenEnabled() {
        Map<String, Object> ctx =
                Map.of(
                        com.devrag.agent.MultihopKeys.CTX_ENABLED,
                        true,
                        com.devrag.agent.MultihopKeys.CTX_SUB_QUERIES,
                        List.of("s1", "s2"),
                        com.devrag.agent.MultihopKeys.CTX_PRE_FUSION_COUNT,
                        8,
                        com.devrag.agent.MultihopKeys.CTX_POST_FUSION_COUNT,
                        5);
        stubChatClientChain("{\"answer\":\"ok\",\"citedSourceIndices\":[]}", List.of(), ctx);

        var response = ragService.answer(new QueryRequest("compositional", null));

        var multihop = response.metadata().multihop();
        assertThat(multihop).isNotNull();
        assertThat(multihop.subQueries()).containsExactly("s1", "s2");
        assertThat(multihop.preFusionCount()).isEqualTo(8);
        assertThat(multihop.postFusionCount()).isEqualTo(5);
    }

    @Test
    void multihopMetadata_absentWhenDisabled() {
        stubChatClientChain(
                "{\"answer\":\"ok\",\"citedSourceIndices\":[]}",
                List.of(),
                Map.of(com.devrag.agent.MultihopKeys.CTX_ENABLED, false));

        var response = ragService.answer(new QueryRequest("atomic", null));

        assertThat(response.metadata().multihop()).isNull();
    }

    @Test
    void noChunks_returnsEmptyCitations() {
        stubChatClientChain("{\"answer\":\"Not covered.\",\"citedSourceIndices\":[]}", List.of());

        var response = ragService.answer(new QueryRequest("Who won the World Series?", null));

        assertThat(response.citations()).isEmpty();
        assertThat(response.metadata().chunksRetrieved()).isZero();
    }

    private void stubChatClientChain(String content, List<Document> documents) {
        stubChatClientChain(content, documents, Map.of());
    }

    private void stubChatClientChain(
            String content, List<Document> documents, Map<String, Object> context) {
        var chatResponse =
                ChatResponse.builder()
                        .generations(List.of(new Generation(new AssistantMessage(content))))
                        .metadata(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT, documents)
                        .build();
        // RagService now reads the post-chain advisor context off ChatClientResponse (for the
        // multi-hop block), so the stub returns a ChatClientResponse carrying that context.
        var clientResponse = ChatClientResponse.builder().chatResponse(chatResponse).build();
        var withContext =
                context.isEmpty()
                        ? clientResponse
                        : clientResponse.mutate().context(new HashMap<>(context)).build();
        when(chatClient.prompt()).thenReturn(chatClientRequestSpec);
        // RagService now calls .advisors(Consumer<AdvisorSpec>); the consumer body is exercised in
        // production, but for unit tests we just need a stub that returns the same spec.
        @SuppressWarnings("unchecked")
        Class<Consumer<ChatClient.AdvisorSpec>> consumerClass =
                (Class<Consumer<ChatClient.AdvisorSpec>>) (Class<?>) Consumer.class;
        when(chatClientRequestSpec.advisors(any(consumerClass))).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.system(anyString())).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.user(anyString())).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.chatClientResponse()).thenReturn(withContext);
    }
}
