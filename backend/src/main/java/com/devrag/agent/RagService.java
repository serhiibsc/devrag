package com.devrag.agent;

import com.devrag.agent.internal.answer.LlmAnswerParser;
import com.devrag.agent.internal.answer.RagMetrics;
import com.devrag.agent.internal.answer.RagPromptBuilder;
import com.devrag.agent.internal.answer.SseAnswerStreamer;
import com.devrag.agent.internal.citation.CitationHydrator;
import com.devrag.common.Mdc;
import com.devrag.common.MultihopMetadata;
import com.devrag.common.QueryRequest;
import com.devrag.common.QueryResponse;
import com.devrag.common.ResponseMetadata;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * Orchestrates the RAG answer pipeline. The heavy lifting is delegated to focused collaborators:
 * {@link RagPromptBuilder} (advisor wiring), {@link LlmAnswerParser} (structured output), {@link
 * RagMetrics} (timers/tokens), {@link CitationHydrator} (server-side citations), and {@link
 * SseAnswerStreamer} (streaming). This class only sequences them and assembles {@link
 * QueryResponse}.
 */
@Slf4j
@Service
public class RagService {

    private final RagPromptBuilder promptBuilder;
    private final LlmAnswerParser parser;
    private final RagMetrics metrics;
    private final CitationHydrator citationHydrator;
    private final SseAnswerStreamer sseStreamer;
    private final String systemPrompt;
    private final String model;
    private final String quarkusRef;

    public RagService(
            RagPromptBuilder promptBuilder,
            LlmAnswerParser parser,
            RagMetrics metrics,
            CitationHydrator citationHydrator,
            SseAnswerStreamer sseStreamer,
            @Value("classpath:prompts/rag-system.md") Resource systemPromptResource,
            @Value("${spring.ai.anthropic.chat.model}") String model,
            @Value("${quarkus.docs.ref}") String quarkusRef) {
        this.promptBuilder = promptBuilder;
        this.parser = parser;
        this.metrics = metrics;
        this.citationHydrator = citationHydrator;
        this.sseStreamer = sseStreamer;
        // Render the static part of the prompt once, substituting the {format} placeholder with the
        // parser's JSON schema. String.replace (not PromptTemplate) because the schema text
        // contains
        // brace characters that PromptTemplate would misparse.
        this.systemPrompt = load(systemPromptResource).replace("{format}", parser.format());
        this.model = model;
        this.quarkusRef = quarkusRef;
    }

    /**
     * Convenience overload (e.g. the {@code answer_question} MCP tool). The caller passes its own
     * {@link ChatClient}; MCP tools pass {@code @Qualifier("mcpStateless")} (invariant #16).
     */
    public QueryResponse answer(String query, @Nullable Integer topK, ChatClient client) {
        return answer(query, topK, null, client);
    }

    /**
     * Corpus-aware overload: {@code corpus} selects the corpus ({@code "auto"} → router); ADR-017.
     */
    public QueryResponse answer(
            String query, @Nullable Integer topK, @Nullable String corpus, ChatClient client) {
        return answer(new QueryRequest(query, topK).withCorpus(corpus), client);
    }

    /**
     * Runs the full RAG pipeline using the supplied {@link ChatClient}. The REST path passes the
     * default bean; MCP tools pass {@code @Qualifier("mcpStateless")} (invariant #16). Memory is
     * opt-in: the advisor is applied only when {@code request.sessionId()} is set, so MCP — which
     * never supplies a session id — is always stateless.
     */
    public QueryResponse answer(QueryRequest request, ChatClient client) {
        // Documents come back via ChatResponse metadata; the multi-hop summary AND the retrieval
        // timing ride the ChatClientResponse advisor context (the retriever writes them, RAA
        // preserves them onto the response context).
        var built = promptBuilder.build(request, client, systemPrompt);
        var rag = timed(() -> built.spec().call().chatClientResponse());
        ChatClientResponse clientResponse = rag.value();
        ChatResponse chatResponse = java.util.Objects.requireNonNull(clientResponse.chatResponse());
        var documents = extractDocuments(chatResponse);
        var parsed = parser.parse(chatResponse);
        var hydration =
                timed(
                        () ->
                                citationHydrator.hydrate(
                                        parsed.citedSourceIndices(), documents, parsed.answer()));
        MultihopMetadata multihop = multihopMetadataOf(clientResponse.context());

        // Query-path timers (ADR-018). totalMs = the full advised call; retrievalMs is measured in
        // the @Primary retriever and read back here; llmMs is the remainder.
        long totalMs = rag.millis();
        long retrievalMs = retrievalMsOf(clientResponse.context());
        long llmMs = Math.max(0, totalMs - retrievalMs);
        String routing = routingLabelOf(clientResponse.context());
        metrics.recordTotal(totalMs, routing);
        metrics.recordLlm(llmMs, routing);
        var tokens = metrics.recordTokens(chatResponse);

        String queryId = correlationId();
        log.debug(
                "answer queryId={} chunks={} citations={} totalMs={} retrievalMs={} llmMs={}"
                        + " hydrationMs={} multihop={}",
                queryId,
                documents.size(),
                hydration.value().size(),
                totalMs,
                retrievalMs,
                llmMs,
                hydration.millis(),
                multihop != null);

        return new QueryResponse(
                queryId,
                parsed.answer(),
                hydration.value(),
                new ResponseMetadata(
                        model,
                        documents.size(),
                        retrievalMs,
                        llmMs,
                        tokens.input(),
                        tokens.output(),
                        quarkusRefOf(documents),
                        parsed.warnings(),
                        multihop,
                        built.interpretedQuery()));
    }

    /** Delimited SSE streaming; delegated to {@link SseAnswerStreamer}. */
    public Flux<ServerSentEvent<String>> streamAnswer(QueryRequest request, ChatClient client) {
        return sseStreamer.stream(request, client);
    }

    // Read-only over the advisor context (Spring AI hands us Map<String, @Nullable Object>); the
    // `?` value type accepts that without a NullAway generics-variance complaint.
    private static long retrievalMsOf(Map<String, ?> context) {
        return context.get(MetricsKeys.RETRIEVAL_MS) instanceof Number n ? n.longValue() : 0L;
    }

    private static String routingLabelOf(Map<String, ?> context) {
        return context.get(RoutingKeys.CTX_LABEL) instanceof String s && !s.isBlank() ? s : "none";
    }

    /** Multi-hop block from the post-chain context, or {@code null} when multi-hop did not run. */
    @SuppressWarnings("unchecked")
    private static @Nullable MultihopMetadata multihopMetadataOf(Map<String, ?> context) {
        if (!Boolean.TRUE.equals(context.get(MultihopKeys.CTX_ENABLED))) {
            return null;
        }
        Object subQueries = context.get(MultihopKeys.CTX_SUB_QUERIES);
        List<String> subs = subQueries instanceof List<?> list ? (List<String>) list : List.of();
        int pre = intOrZero(context.get(MultihopKeys.CTX_PRE_FUSION_COUNT));
        int post = intOrZero(context.get(MultihopKeys.CTX_POST_FUSION_COUNT));
        return new MultihopMetadata(subs, pre, post);
    }

    private static int intOrZero(@Nullable Object value) {
        return value instanceof Integer i ? i : 0;
    }

    private static List<Document> extractDocuments(@Nullable ChatResponse response) {
        if (response == null) {
            return List.of();
        }
        Object docs =
                response.getMetadata()
                        .getOrDefault(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT, List.of());
        return docs instanceof List<?> list
                ? list.stream().map(Document.class::cast).toList()
                : List.of();
    }

    private String quarkusRefOf(List<Document> documents) {
        return documents.stream()
                .findFirst()
                .map(d -> (String) d.getMetadata().getOrDefault("quarkus_ref", quarkusRef))
                .orElse(quarkusRef);
    }

    private static String correlationId() {
        return Optional.ofNullable(MDC.get(Mdc.CORRELATION_ID))
                .orElseGet(() -> UUID.randomUUID().toString());
    }

    private static String load(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + resource.getFilename(), e);
        }
    }

    private static <T> Timed<T> timed(Supplier<T> action) {
        long start = System.nanoTime();
        T value = action.get();
        return new Timed<>(value, (System.nanoTime() - start) / 1_000_000);
    }

    private record Timed<T>(T value, long millis) {}
}
