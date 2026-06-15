package com.devrag.agent;

import com.devrag.agent.internal.CitationHydrator;
import com.devrag.agent.internal.LlmRagAnswer;
import com.devrag.agent.internal.PreRetrievalClassificationAdvisor;
// RoutingKeys is in the same package; explicit import not required, but referenced via fully
// qualified name in javadoc to avoid ambiguity. Code body uses RoutingKeys.* directly.
import com.devrag.common.Citation;
import com.devrag.common.Mdc;
import com.devrag.common.MultihopMetadata;
import com.devrag.common.QueryRequest;
import com.devrag.common.QueryResponse;
import com.devrag.common.ResponseMetadata;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Service
public class RagService {

    private static final String PARSE_FAILED_WARNING = "structured-output-parse-failed";
    private static final String CITATION_LINE_MISSING_WARNING = "citation-line-missing";

    /** Delimiter the streaming prompt emits before the citation indices line. */
    private static final String CITED_DELIMITER = "\nCITED:";

    private static final Pattern CITED_PATTERN = Pattern.compile("\\nCITED:\\s*\\[(.*?)\\]");
    private static final BeanOutputConverter<LlmRagAnswer> CONVERTER =
            new BeanOutputConverter<>(LlmRagAnswer.class);

    private final RetrievalAugmentationAdvisor ragAdvisor;
    private final PreRetrievalClassificationAdvisor classificationAdvisor;
    private final MessageChatMemoryAdvisor memoryAdvisor;
    private final CitationHydrator citationHydrator;
    private final JsonMapper jsonMapper;
    private final MeterRegistry meterRegistry;
    private final String systemPrompt;
    private final String streamingSystemPrompt;
    private final String model;
    private final String quarkusRef;

    public RagService(
            RetrievalAugmentationAdvisor ragAdvisor,
            PreRetrievalClassificationAdvisor classificationAdvisor,
            MessageChatMemoryAdvisor memoryAdvisor,
            CitationHydrator citationHydrator,
            JsonMapper jsonMapper,
            MeterRegistry meterRegistry,
            @Value("classpath:prompts/rag-system.md") Resource systemPromptResource,
            @Value("classpath:prompts/rag-system-streaming.md") Resource streamingPromptResource,
            @Value("${spring.ai.anthropic.chat.model}") String model,
            @Value("${quarkus.docs.ref}") String quarkusRef) {
        this.ragAdvisor = ragAdvisor;
        this.classificationAdvisor = classificationAdvisor;
        this.memoryAdvisor = memoryAdvisor;
        this.citationHydrator = citationHydrator;
        this.jsonMapper = jsonMapper;
        this.meterRegistry = meterRegistry;
        // Render the static part of the prompt once, substituting the format placeholder with
        // BeanOutputConverter's JSON schema. String.replace is used instead of PromptTemplate
        // because the schema text contains brace characters that PromptTemplate would misparse.
        this.systemPrompt = load(systemPromptResource).replace("{format}", CONVERTER.getFormat());
        // Streaming prompt has no JSON envelope (incompatible with token-streaming UX, ADR-015
        // D7.2); it asks for prose + a trailing CITED line, so there is no {format} substitution.
        this.streamingSystemPrompt = load(streamingPromptResource);
        this.model = model;
        this.quarkusRef = quarkusRef;
    }

    /**
     * Convenience overload (e.g. the {@code answer_question} MCP tool). The caller passes its own
     * {@link ChatClient}; MCP tools pass {@code @Qualifier("mcpStateless")} (invariant #16).
     */
    public QueryResponse answer(String query, @Nullable Integer topK, ChatClient client) {
        return answer(new QueryRequest(query, topK), client);
    }

    /**
     * Runs the full RAG pipeline using the supplied {@link ChatClient}. The REST path passes the
     * default bean; MCP tools pass {@code @Qualifier("mcpStateless")} (invariant #16, ADR-012
     * D12.2). Memory is opt-in: the advisor is applied only when {@code request.sessionId()} is set
     * (see {@link #promptSpec}), so MCP — which never supplies a session id — is always stateless.
     */
    public QueryResponse answer(QueryRequest request, ChatClient client) {
        // Documents come back via ChatResponse metadata; the multi-hop summary AND the retrieval
        // timing ride the ChatClientResponse advisor context (the retriever writes them, RAA
        // preserves them onto the response context).
        var rag = timed(() -> callLlm(request, client));
        ChatClientResponse clientResponse = rag.value();
        ChatResponse chatResponse = clientResponse.chatResponse();
        var documents = extractDocuments(chatResponse);
        var parsed = parse(chatResponse);
        var hydration =
                timed(() -> citationHydrator.hydrate(parsed.citedSourceIndices(), documents));
        MultihopMetadata multihop = multihopMetadataOf(clientResponse.context());

        // Query-path timers (ADR-018). totalMs = the full advised call; retrievalMs is measured in
        // the @Primary retriever and read back here; llmMs is the remainder. Tagged by routing
        // label only (low cardinality, gotcha #2).
        long totalMs = rag.millis();
        long retrievalMs = retrievalMsOf(clientResponse.context());
        long llmMs = Math.max(0, totalMs - retrievalMs);
        String routing = routingLabelOf(clientResponse.context());
        recordTimer("devrag.rag.total", totalMs, routing);
        recordTimer("devrag.rag.llm", llmMs, routing);
        TokenCounts tokens = recordTokens(chatResponse);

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
                        multihop));
    }

    private void recordTimer(String name, long millis, String routing) {
        Timer.builder(name)
                .tag("routing", routing)
                .register(meterRegistry)
                .record(Duration.ofMillis(millis));
    }

    /**
     * Records token usage to the {@code devrag.rag.tokens} summary (tagged {@code
     * type=input|output}) and returns the counts for the response metadata — extracted once, used
     * for both.
     */
    private TokenCounts recordTokens(@Nullable ChatResponse response) {
        var usage = response == null ? null : response.getMetadata().getUsage();
        if (usage == null) {
            return TokenCounts.ZERO;
        }
        int in = orZero(usage.getPromptTokens());
        int out = orZero(usage.getCompletionTokens());
        tokenSummary("input").record(in);
        tokenSummary("output").record(out);
        return new TokenCounts(in, out);
    }

    private static int orZero(@Nullable Integer value) {
        return value == null ? 0 : value;
    }

    private record TokenCounts(int input, int output) {
        static final TokenCounts ZERO = new TokenCounts(0, 0);
    }

    private DistributionSummary tokenSummary(String type) {
        return DistributionSummary.builder("devrag.rag.tokens")
                .tag("type", type)
                .register(meterRegistry);
    }

    private static long retrievalMsOf(Map<String, Object> context) {
        return context.get(MetricsKeys.RETRIEVAL_MS) instanceof Number n ? n.longValue() : 0L;
    }

    private static String routingLabelOf(Map<String, Object> context) {
        return context.get(RoutingKeys.CTX_LABEL) instanceof String s && !s.isBlank() ? s : "none";
    }

    /**
     * Delimited SSE streaming (ADR-015 D7.2 → c.2). The streaming prompt emits prose + a trailing
     * {@code CITED: [..]} line instead of a JSON envelope (which is incompatible with
     * token-streaming UX), so the {@code token} events are clean prose deltas. The advisor chain
     * (classification → memory → RAA) is identical to {@link #answer}; only {@code .call()} becomes
     * {@code .stream()}. Documents for citation hydration ride the finish-reason response's
     * metadata (RAA's {@code after()} only runs on that emission — {@code
     * BaseAdvisor.adviseStream}), so the stream reads {@link ChatClientResponse} rather than bare
     * {@code .content()}.
     *
     * <p>Delimiter handling: deltas are emitted as {@code token} events until the running buffer
     * first contains {@value #CITED_DELIMITER}; from then on deltas are only collected (the
     * citation line never leaks to the UI). On completion the {@code CITED:} indices are parsed and
     * hydrated into one {@code citations} event (ADR-009 index-only contract preserved).
     *
     * <p>Event shapes: {@code token} (prose delta), {@code citations} (JSON array), {@code warning}
     * ({@value #CITATION_LINE_MISSING_WARNING} when the line is absent/malformed), {@code error}
     * (on LLM failure; the Flux then completes).
     */
    public Flux<ServerSentEvent<String>> streamAnswer(QueryRequest request, ChatClient client) {
        StringBuilder buffer = new StringBuilder();
        AtomicReference<List<Document>> documents = new AtomicReference<>(List.of());
        AtomicBoolean citedReached = new AtomicBoolean(false);

        Flux<ServerSentEvent<String>> tokens =
                promptSpec(request, client, streamingSystemPrompt).stream()
                        .chatClientResponse()
                        .doOnNext(response -> captureDocuments(response, documents))
                        .map(RagService::deltaText)
                        .filter(delta -> !delta.isEmpty())
                        .<ServerSentEvent<String>>handle(
                                (delta, sink) -> {
                                    buffer.append(delta);
                                    if (citedReached.get()) {
                                        return; // past the delimiter: collect only, never emit
                                    }
                                    if (buffer.indexOf(CITED_DELIMITER) >= 0) {
                                        citedReached.set(true); // this delta opened the CITED line
                                    } else {
                                        sink.next(sse("token", delta));
                                    }
                                });

        Flux<ServerSentEvent<String>> citations =
                Flux.defer(() -> citationEvents(buffer.toString(), documents.get()));

        return tokens.concatWith(citations).onErrorResume(this::errorEvent);
    }

    /**
     * Runs the advised call (classification → RAA). Returns {@link ChatClientResponse} (not just
     * {@link ChatResponse}) for its post-chain advisor context, which carries the multi-hop counts.
     */
    private ChatClientResponse callLlm(QueryRequest request, ChatClient client) {
        return promptSpec(request, client, systemPrompt).call().chatClientResponse();
    }

    /**
     * Builds the prompt + advisor wiring shared by the sync and streaming paths (they differ only
     * in {@code systemPromptText}). An explicit request {@code topK} is pre-written to the context
     * so the advisor skips classify. The {@code MessageChatMemoryAdvisor} is added <em>only</em>
     * when a non-blank {@code sessionId} is present — the advisor requires a non-null {@code
     * CONVERSATION_ID}, so a session-less request (or any MCP call) must run without it. Advisor
     * order ({@code classify -100 → memory -50 → RAA 0}) is set by {@code getOrder()}, not
     * insertion.
     */
    private ChatClient.ChatClientRequestSpec promptSpec(
            QueryRequest request, ChatClient client, String systemPromptText) {
        Integer topK = request.topK();
        String sessionId = request.sessionId();
        boolean withMemory = sessionId != null && !sessionId.isBlank();
        return client.prompt()
                .advisors(
                        spec -> {
                            if (withMemory) {
                                spec.advisors(classificationAdvisor, memoryAdvisor, ragAdvisor);
                                spec.param(ChatMemory.CONVERSATION_ID, sessionId);
                            } else {
                                spec.advisors(classificationAdvisor, ragAdvisor);
                            }
                            if (topK != null) {
                                spec.param(RoutingKeys.CTX_TOP_K, topK);
                                spec.param(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_EXPLICIT);
                            }
                        })
                .system(systemPromptText)
                .user(request.query());
    }

    /** Captures the retrieved documents off the finish-reason response (RAA writes them there). */
    private static void captureDocuments(
            ChatClientResponse response, AtomicReference<List<Document>> sink) {
        List<Document> docs = extractDocuments(response.chatResponse());
        if (!docs.isEmpty()) {
            sink.set(docs);
        }
    }

    /** Content delta of a streamed response, or empty string when this chunk carries no text. */
    private static String deltaText(ChatClientResponse response) {
        ChatResponse chatResponse = response.chatResponse();
        var result = chatResponse == null ? null : chatResponse.getResult();
        if (result == null) {
            return "";
        }
        String text = result.getOutput().getText();
        return text == null ? "" : text;
    }

    /**
     * Parses the trailing {@code CITED: [..]} line from the accumulated stream text and emits the
     * terminal {@code citations} event (ADR-009 hydration, server-side — the LLM supplied only
     * 1-based indices). A missing or malformed line degrades to empty citations + a {@code warning}
     * event ({@value #CITATION_LINE_MISSING_WARNING}). An empty {@code CITED: []} is valid (no
     * sources used) and emits empty citations without a warning.
     */
    private Flux<ServerSentEvent<String>> citationEvents(String text, List<Document> documents) {
        Matcher matcher = CITED_PATTERN.matcher(text);
        if (!matcher.find()) {
            log.warn("{}: no CITED line in stream output", CITATION_LINE_MISSING_WARNING);
            return citationWarning();
        }
        try {
            List<Integer> indices = parseIndices(matcher.group(1));
            List<Citation> citations = citationHydrator.hydrate(indices, documents);
            return Flux.just(sse("citations", toJson(citations)));
        } catch (RuntimeException e) {
            log.warn(
                    "{}: malformed CITED line ({})", CITATION_LINE_MISSING_WARNING, e.getMessage());
            return citationWarning();
        }
    }

    private Flux<ServerSentEvent<String>> citationWarning() {
        return Flux.just(
                sse("citations", toJson(List.of())), sse("warning", CITATION_LINE_MISSING_WARNING));
    }

    /** Parses the comma-separated 1-based indices inside the {@code CITED:} brackets. */
    private static List<Integer> parseIndices(String inner) {
        String trimmed = inner.trim();
        if (trimmed.isEmpty()) {
            return List.of();
        }
        return Arrays.stream(trimmed.split(","))
                .map(String::trim)
                .filter(token -> !token.isEmpty())
                .map(Integer::parseInt)
                .toList();
    }

    private Flux<ServerSentEvent<String>> errorEvent(Throwable error) {
        log.warn("stream failed: {}", error.toString());
        return Flux.just(
                sse("error", Optional.ofNullable(error.getMessage()).orElse("stream-error")));
    }

    private static ServerSentEvent<String> sse(String event, String data) {
        return ServerSentEvent.builder(data).event(event).build();
    }

    private String toJson(Object value) {
        // Jackson 3 (tools.jackson) throws an unchecked JacksonException — no checked handling.
        return jsonMapper.writeValueAsString(value);
    }

    /** Multi-hop block from the post-chain context, or {@code null} when multi-hop did not run. */
    @SuppressWarnings("unchecked")
    private static @Nullable MultihopMetadata multihopMetadataOf(Map<String, Object> context) {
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

    /** Parses the structured LLM output, degrading to the raw text on malformed JSON. */
    private ParsedAnswer parse(ChatResponse response) {
        String raw = response.getResult().getOutput().getText();
        try {
            LlmRagAnswer answer = CONVERTER.convert(raw);
            return new ParsedAnswer(answer.answer(), answer.citedSourceIndices(), List.of());
        } catch (RuntimeException e) {
            log.warn("{}: {}", PARSE_FAILED_WARNING, e.getMessage());
            return new ParsedAnswer(raw, List.of(), List.of(PARSE_FAILED_WARNING));
        }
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

    private record ParsedAnswer(
            String answer, List<Integer> citedSourceIndices, List<String> warnings) {}
}
