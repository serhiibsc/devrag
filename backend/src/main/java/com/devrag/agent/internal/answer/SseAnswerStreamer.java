package com.devrag.agent.internal.answer;

import com.devrag.agent.ConversationService;
import com.devrag.agent.internal.citation.CitationHydrator;
import com.devrag.common.Citation;
import com.devrag.common.QueryRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

/**
 * Delimited SSE streaming (ADR-015 D7.2 → c.2). The streaming prompt emits prose + a trailing
 * {@code CITED: [..]} line instead of a JSON envelope (incompatible with token-streaming UX), so
 * the {@code token} events are clean prose deltas. The advisor chain is identical to the sync path
 * (shared via {@link RagPromptBuilder}); only {@code .call()} becomes {@code .stream()}. Documents
 * for citation hydration ride the finish-reason response's metadata (RAA's {@code after()} only
 * runs on that emission — {@code BaseAdvisor.adviseStream}), so the stream reads {@link
 * ChatClientResponse}.
 *
 * <p>Delimiter handling: deltas are emitted as {@code token} events until the running buffer first
 * contains {@value #CITED_DELIMITER}; from then on deltas are only collected (the citation line
 * never leaks to the UI). On completion the {@code CITED:} indices are parsed and hydrated into one
 * {@code citations} event. Event shapes: {@code token} (prose delta), {@code citations} (JSON
 * array), {@code warning} ({@value #CITATION_LINE_MISSING_WARNING} when the line is
 * absent/malformed), {@code error} (on LLM failure; the Flux then completes).
 */
@Slf4j
@Component
public class SseAnswerStreamer {

    private static final String CITATION_LINE_MISSING_WARNING = "citation-line-missing";

    /**
     * Matches the trailing {@code CITED: [..]} line tolerant of a missing leading newline — Sonnet
     * doesn't always honour the prompt's "on a new line", and a {@code \n}-anchored pattern then
     * both leaks the line as prose and fails to parse it (no citations). {@code [^\]]*} captures
     * the indices up to the closing bracket; an empty {@code CITED: []} is valid (no sources).
     */
    private static final Pattern CITED_PATTERN = Pattern.compile("CITED:\\s*\\[([^\\]]*)\\]");

    private final RagPromptBuilder promptBuilder;
    private final CitationHydrator citationHydrator;
    private final ConversationService conversationService;
    private final JsonMapper jsonMapper;
    private final String streamingSystemPrompt;

    public SseAnswerStreamer(
            RagPromptBuilder promptBuilder,
            CitationHydrator citationHydrator,
            ConversationService conversationService,
            JsonMapper jsonMapper,
            @Value("classpath:prompts/rag-system-streaming.md") Resource streamingPromptResource) {
        this.promptBuilder = promptBuilder;
        this.citationHydrator = citationHydrator;
        this.conversationService = conversationService;
        this.jsonMapper = jsonMapper;
        // Streaming prompt has no JSON envelope (ADR-015 D7.2); it asks for prose + a trailing
        // CITED
        // line, so there is no {format} substitution.
        this.streamingSystemPrompt = load(streamingPromptResource);
    }

    public Flux<ServerSentEvent<String>> stream(QueryRequest request, ChatClient client) {
        CitedLineFilter filter = new CitedLineFilter();
        AtomicReference<List<Document>> documents = new AtomicReference<>(List.of());

        var built = promptBuilder.build(request, client, streamingSystemPrompt);

        Flux<ServerSentEvent<String>> tokens =
                built.spec().stream()
                        .chatClientResponse()
                        .doOnNext(response -> captureDocuments(response, documents))
                        .map(SseAnswerStreamer::deltaText)
                        .filter(delta -> !delta.isEmpty())
                        .<ServerSentEvent<String>>handle(
                                (delta, sink) -> {
                                    String prose = filter.accept(delta);
                                    if (!prose.isEmpty()) {
                                        sink.next(sse("token", prose));
                                    }
                                });

        Flux<ServerSentEvent<String>> citations =
                Flux.defer(
                        () -> {
                            // No CITED line ever arrived → the held-back tail is real prose, flush
                            // it.
                            String flushed = filter.flush();
                            Flux<ServerSentEvent<String>> pre =
                                    flushed.isEmpty()
                                            ? Flux.empty()
                                            : Flux.just(sse("token", flushed));
                            return pre.concatWith(
                                    citationEvents(
                                            filter.fullText(),
                                            java.util.Objects.requireNonNullElse(
                                                    documents.get(), List.<Document>of()),
                                            request.sessionId()));
                        });

        // "Interpreted as …": when a multi-turn follow-up was condensed to a standalone query,
        // emit it first so the UI can show the rewrite before the answer streams in.
        String interpreted = built.interpretedQuery();
        Flux<ServerSentEvent<String>> head =
                interpreted == null ? Flux.empty() : Flux.just(sse("interpreted", interpreted));

        return head.concatWith(tokens).concatWith(citations).onErrorResume(this::errorEvent);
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

    private static List<Document> extractDocuments(
            @org.jspecify.annotations.Nullable ChatResponse response) {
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

    /**
     * Parses the trailing {@code CITED: [..]} line from the accumulated stream text and emits the
     * terminal {@code citations} event (server-side hydration — the LLM supplied only 1-based
     * indices). A missing or malformed line degrades to empty citations + a {@code warning} event.
     * An empty {@code CITED: []} is valid (no sources used) and emits empty citations without a
     * warning.
     */
    private Flux<ServerSentEvent<String>> citationEvents(
            String text, List<Document> documents, @Nullable String sessionId) {
        Matcher matcher = CITED_PATTERN.matcher(text);
        if (!matcher.find()) {
            log.warn("{}: no CITED line in stream output", CITATION_LINE_MISSING_WARNING);
            conversationService.recordCitations(sessionId, List.of());
            return citationWarning();
        }
        // Answer prose = everything before the CITED line; it feeds the text-fragment overlap.
        String answer = text.substring(0, matcher.start()).strip();
        try {
            List<Integer> indices = parseIndices(matcher.group(1));
            List<Citation> citations = citationHydrator.hydrate(indices, documents, answer);
            // Persist so a reopened conversation can render its sources (chat memory drops them).
            // Always exactly one record per answer (empty on the warning paths) → replay stays
            // aligned with the assistant message the memory advisor stored this turn.
            conversationService.recordCitations(sessionId, citations);
            return Flux.just(sse("citations", toJson(citations)));
        } catch (RuntimeException e) {
            log.warn(
                    "{}: malformed CITED line ({})", CITATION_LINE_MISSING_WARNING, e.getMessage());
            conversationService.recordCitations(sessionId, List.of());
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

    private static String load(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + resource.getFilename(), e);
        }
    }
}
