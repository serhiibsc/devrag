package com.devrag.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.devrag.agent.internal.CitationHydrator;
import com.devrag.common.QueryRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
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

    CitationHydrator citationHydrator = new CitationHydrator();
    RagService ragService;

    @BeforeEach
    void setUp() {
        when(chatClientBuilder.build()).thenReturn(chatClient);
        ragService =
                new RagService(
                        chatClientBuilder,
                        ragAdvisor,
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
    void noChunks_returnsEmptyCitations() {
        stubChatClientChain("{\"answer\":\"Not covered.\",\"citedSourceIndices\":[]}", List.of());

        var response = ragService.answer(new QueryRequest("Who won the World Series?", null));

        assertThat(response.citations()).isEmpty();
        assertThat(response.metadata().chunksRetrieved()).isZero();
    }

    private void stubChatClientChain(String content, List<Document> documents) {
        var chatResponse =
                ChatResponse.builder()
                        .generations(List.of(new Generation(new AssistantMessage(content))))
                        .metadata(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT, documents)
                        .build();
        when(chatClient.prompt()).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.advisors(any(Advisor.class))).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.system(anyString())).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.user(anyString())).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.chatResponse()).thenReturn(chatResponse);
    }
}
