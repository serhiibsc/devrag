package com.devrag.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.devrag.agent.internal.answer.LlmAnswerParser;
import com.devrag.agent.internal.answer.RagMetrics;
import com.devrag.agent.internal.answer.RagPromptBuilder;
import com.devrag.agent.internal.answer.SseAnswerStreamer;
import com.devrag.agent.internal.citation.CitationHydrator;
import com.devrag.agent.internal.routing.FilterExtractor;
import com.devrag.agent.internal.routing.PreRetrievalClassificationAdvisor;
import com.devrag.agent.internal.routing.QueryContextualizer;
import com.devrag.common.QueryRequest;
import com.devrag.retrieval.FilterSpec;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class RagServiceTest {

    @Mock ChatClient chatClient;
    @Mock ChatClient.ChatClientRequestSpec chatClientRequestSpec;
    @Mock ChatClient.CallResponseSpec callResponseSpec;
    @Mock ChatClient.StreamResponseSpec streamResponseSpec;
    @Mock RetrievalAugmentationAdvisor ragAdvisor;
    @Mock PreRetrievalClassificationAdvisor classificationAdvisor;
    @Mock MessageChatMemoryAdvisor memoryAdvisor;
    @Mock QueryContextualizer queryContextualizer;
    @Mock FilterExtractor filterExtractor;
    @Mock ConversationService conversationService;

    CitationHydrator citationHydrator =
            new CitationHydrator(new RagRetrievalProperties(5, 0.5, 200));
    RagService ragService;

    @BeforeEach
    void setUp() {
        // Pass-through by default: most tests cover answer/stream shape, not contextualization
        // (lenient so the rewrite tests can override it without a strict-stub complaint).
        lenient()
                .when(queryContextualizer.contextualize(anyString(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(filterExtractor.extract(anyString())).thenReturn(FilterSpec.none());
        var promptBuilder =
                new RagPromptBuilder(
                        ragAdvisor,
                        classificationAdvisor,
                        memoryAdvisor,
                        queryContextualizer,
                        filterExtractor);
        var sseStreamer =
                new SseAnswerStreamer(
                        promptBuilder,
                        citationHydrator,
                        conversationService,
                        JsonMapper.builder().build(),
                        new ClassPathResource("prompts/rag-system-streaming.md"));
        ragService =
                new RagService(
                        promptBuilder,
                        new LlmAnswerParser(),
                        new RagMetrics(new SimpleMeterRegistry()),
                        citationHydrator,
                        sseStreamer,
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

        var response =
                ragService.answer(new QueryRequest("How do I configure HTTPS?", null), chatClient);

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

        var response = ragService.answer(new QueryRequest("test", null), chatClient);

        assertThat(response.answer()).isEqualTo("NOT_JSON_AT_ALL");
        assertThat(response.citations()).isEmpty();
        assertThat(response.metadata().warnings()).contains("structured-output-parse-failed");
    }

    @Test
    void multihopMetadata_presentWhenEnabled() {
        var ctx =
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

        var response = ragService.answer(new QueryRequest("compositional", null), chatClient);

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

        var response = ragService.answer(new QueryRequest("atomic", null), chatClient);

        assertThat(response.metadata().multihop()).isNull();
    }

    @Test
    void noChunks_returnsEmptyCitations() {
        stubChatClientChain("{\"answer\":\"Not covered.\",\"citedSourceIndices\":[]}", List.of());

        var response =
                ragService.answer(new QueryRequest("Who won the World Series?", null), chatClient);

        assertThat(response.citations()).isEmpty();
        assertThat(response.metadata().chunksRetrieved()).isZero();
    }

    @Test
    void streamAnswer_emitsCleanProseTokens_thenCitations_andSuppressesCitedLine() {
        var doc =
                Document.builder()
                        .id("id-0")
                        .text("Quarkus SSL text")
                        .metadata(
                                Map.of(
                                        "title", "SSL Guide",
                                        "file_path", "ssl.adoc",
                                        "source", "https://example/ssl.adoc",
                                        "quarkus_ref", "3.36.0"))
                        .score(0.9)
                        .build();

        // Delimited streaming format: clean prose deltas, then a trailing CITED line on the
        // finish-reason chunk (which also carries the documents per BaseAdvisor.adviseStream).
        stubStream(
                List.of(
                        clientResponse("Use the ", List.of()),
                        clientResponse("ssl config [1].", List.of()),
                        clientResponse("\nCITED: [1]", List.of(doc))));

        var events =
                ragService
                        .streamAnswer(new QueryRequest("How do I enable SSL?", null), chatClient)
                        .collectList()
                        .block();

        assertThat(events).isNotNull();
        // The contract is the reassembled prose, not the token-chunk boundaries: the streamer holds
        // back a short tail to guard a `CITED:` marker split across deltas, so it re-chunks the
        // stream. Joining the token events must reproduce the prose, with the CITED line stripped.
        var prose =
                events.stream()
                        .filter(e -> "token".equals(e.event()))
                        .map(ServerSentEvent::data)
                        .collect(java.util.stream.Collectors.joining());
        assertThat(prose).isEqualTo("Use the ssl config [1].");
        assertThat(events).noneMatch(e -> e.data() != null && e.data().contains("CITED"));
        // Terminal event is the hydrated citations payload.
        var last = events.get(events.size() - 1);
        assertThat(last.event()).isEqualTo("citations");
        assertThat(last.data()).contains("SSL Guide").contains("https://example/ssl.adoc");
        assertThat(events).extracting(ServerSentEvent::event).doesNotContain("warning", "error");
    }

    @Test
    void streamAnswer_missingCitedLine_emitsEmptyCitations_andWarning() {
        stubStream(List.of(clientResponse("An answer with no citation line.", List.of())));

        var events =
                ragService
                        .streamAnswer(new QueryRequest("missing", null), chatClient)
                        .collectList()
                        .block();

        assertThat(events).isNotNull();
        assertThat(events).extracting(ServerSentEvent::event).containsSubsequence("token");
        assertCitationWarning(events);
    }

    @Test
    void streamAnswer_malformedCitedLine_emitsEmptyCitations_andWarning() {
        stubStream(
                List.of(
                        clientResponse("Some answer [1].", List.of()),
                        clientResponse("\nCITED: [abc]", List.of())));

        var events =
                ragService
                        .streamAnswer(new QueryRequest("malformed", null), chatClient)
                        .collectList()
                        .block();

        assertThat(events).isNotNull();
        assertCitationWarning(events);
    }

    @Test
    void interpretedQuery_inMetadata_whenFollowUpRewritten() {
        when(queryContextualizer.contextualize(anyString(), any()))
                .thenReturn("how to disable Quarkus dev services");
        stubChatClientChain(
                "{\"answer\":\"Set quarkus.devservices.enabled=false.\",\"citedSourceIndices\":[]}",
                List.of());

        var response =
                ragService.answer(new QueryRequest("how do I disable them?", null), chatClient);

        assertThat(response.metadata().interpretedQuery())
                .isEqualTo("how to disable Quarkus dev services");
        // The prompt's user message stays the verbatim follow-up (memory stores what was typed).
        verify(chatClientRequestSpec).user("how do I disable them?");
    }

    @Test
    void interpretedQuery_null_whenNotRewritten() {
        // Default pass-through stub → contextualized == raw → nothing to surface.
        stubChatClientChain("{\"answer\":\"ok\",\"citedSourceIndices\":[]}", List.of());

        var response =
                ragService.answer(new QueryRequest("a standalone question", null), chatClient);

        assertThat(response.metadata().interpretedQuery()).isNull();
    }

    @Test
    void streamAnswer_emitsInterpretedEventFirst_whenFollowUpRewritten() {
        when(queryContextualizer.contextualize(anyString(), any()))
                .thenReturn("how to disable Quarkus dev services");
        stubStream(
                List.of(
                        clientResponse("Set it to false [1].", List.of()),
                        clientResponse("\nCITED: []", List.of())));

        var events =
                ragService
                        .streamAnswer(new QueryRequest("how do I disable them?", null), chatClient)
                        .collectList()
                        .block();

        assertThat(events).isNotNull();
        // The rewrite is the very first frame, before any prose token.
        assertThat(events.get(0).event()).isEqualTo("interpreted");
        assertThat(events.get(0).data()).isEqualTo("how to disable Quarkus dev services");
        // The streamed prompt's user message is the verbatim follow-up (memory stores it).
        verify(chatClientRequestSpec).user("how do I disable them?");
    }

    @Test
    void streamAnswer_noInterpretedEvent_whenNotRewritten() {
        stubStream(List.of(clientResponse("An answer [1].\nCITED: []", List.of())));

        var events =
                ragService
                        .streamAnswer(new QueryRequest("standalone", null), chatClient)
                        .collectList()
                        .block();

        assertThat(events).isNotNull();
        assertThat(events).extracting(ServerSentEvent::event).doesNotContain("interpreted");
    }

    private static void assertCitationWarning(List<ServerSentEvent<String>> events) {
        assertThat(events).extracting(ServerSentEvent::event).contains("citations", "warning");
        var citations =
                events.stream()
                        .filter(e -> "citations".equals(e.event()))
                        .findFirst()
                        .orElseThrow();
        assertThat(citations.data()).isEqualTo("[]");
        var warning =
                events.stream().filter(e -> "warning".equals(e.event())).findFirst().orElseThrow();
        assertThat(warning.data()).isEqualTo("citation-line-missing");
    }

    private ChatClientResponse clientResponse(String delta, List<Document> documents) {
        var builder =
                ChatResponse.builder()
                        .generations(List.of(new Generation(new AssistantMessage(delta))));
        if (!documents.isEmpty()) {
            builder.metadata(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT, documents);
        }
        return ChatClientResponse.builder().chatResponse(builder.build()).build();
    }

    private void stubStream(List<ChatClientResponse> responses) {
        when(chatClient.prompt()).thenReturn(chatClientRequestSpec);
        @SuppressWarnings("unchecked")
        var consumerClass = (Class<Consumer<ChatClient.AdvisorSpec>>) (Class<?>) Consumer.class;
        when(chatClientRequestSpec.advisors(any(consumerClass))).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.system(anyString())).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.user(anyString())).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.stream()).thenReturn(streamResponseSpec);
        when(streamResponseSpec.chatClientResponse()).thenReturn(Flux.fromIterable(responses));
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
        var consumerClass = (Class<Consumer<ChatClient.AdvisorSpec>>) (Class<?>) Consumer.class;
        when(chatClientRequestSpec.advisors(any(consumerClass))).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.system(anyString())).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.user(anyString())).thenReturn(chatClientRequestSpec);
        when(chatClientRequestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.chatClientResponse()).thenReturn(withContext);
    }
}
