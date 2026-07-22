package com.devrag.agent.internal.answer;

import com.devrag.agent.ConversationService;
import com.devrag.agent.internal.Prompts;
import com.devrag.agent.internal.citation.CitationHydrator;
import com.devrag.common.CorpusIds;
import com.devrag.common.QueryRequest;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.document.Document;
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
        this.streamingSystemPrompt = Prompts.load(streamingPromptResource);
    }

    public Flux<ServerSentEvent<String>> stream(QueryRequest request, ChatClient client) {
        var filter = new CitedLineFilter();
        var documents = new AtomicReference<List<Document>>(List.of());
        var built = promptBuilder.build(request, client, streamingSystemPrompt);
        // The "Sources" chip is auto-mode only, and is derived at the end from the retrieved
        // documents' corpus stamp (which rides the finish-reason response, like the documents
        // themselves) — the advisor context does NOT reliably propagate onto streamed responses.
        boolean auto = CorpusIds.AUTO.equalsIgnoreCase(request.corpus());

        return interpretationChips(built)
                .concatWith(proseTokenEvents(built, filter, documents))
                .concatWith(
                        Flux.defer(
                                () ->
                                        heldBackTailThenCitations(
                                                filter,
                                                documents.get(),
                                                auto,
                                                request.sessionId())))
                .onErrorResume(this::errorEvent);
    }

    /**
     * The "Interpreted as …" and inferred-filter chips, emitted before the answer streams so the UI
     * shows the query rewrite and which speaker's speeches are being searched.
     */
    private static Flux<ServerSentEvent<String>> interpretationChips(
            RagPromptBuilder.BuiltPrompt built) {
        var interpreted = built.interpretedQuery();
        var inferredFilter = built.inferredFilter();
        return Flux.concat(
                interpreted == null ? Flux.empty() : Flux.just(sse("interpreted", interpreted)),
                inferredFilter == null ? Flux.empty() : Flux.just(sse("filter", inferredFilter)));
    }

    /** Prose deltas as {@code token} events; the filter withholds the {@code CITED:} tail. */
    private Flux<ServerSentEvent<String>> proseTokenEvents(
            RagPromptBuilder.BuiltPrompt built,
            CitedLineFilter filter,
            AtomicReference<List<Document>> documents) {
        return built.spec().stream()
                .chatClientResponse()
                .doOnNext(response -> captureDocuments(response, documents))
                .map(SseAnswerStreamer::deltaText)
                .filter(delta -> !delta.isEmpty())
                .<ServerSentEvent<String>>handle(
                        (delta, sink) -> {
                            var prose = filter.accept(delta);
                            if (!prose.isEmpty()) {
                                sink.next(sse("token", prose));
                            }
                        });
    }

    /**
     * When no {@code CITED:} line ever arrived, the held-back tail is real prose — flush it as a
     * final {@code token} event. Then emit the "Sources" {@code corpus} event (auto mode only) and
     * the terminal {@code citations} event — {@code citations} stays last so replay/ordering hold.
     */
    private Flux<ServerSentEvent<String>> heldBackTailThenCitations(
            CitedLineFilter filter,
            List<Document> documents,
            boolean auto,
            @Nullable String sessionId) {
        var flushed = filter.flush();
        Flux<ServerSentEvent<String>> pre =
                flushed.isEmpty() ? Flux.empty() : Flux.just(sse("token", flushed));
        var usedCorpora = auto ? ResponseDocuments.distinctCorpora(documents) : List.<String>of();
        Flux<ServerSentEvent<String>> corpus =
                usedCorpora.isEmpty()
                        ? Flux.empty()
                        : Flux.just(sse("corpus", toJson(usedCorpora)));
        return pre.concatWith(corpus)
                .concatWith(citationEvents(filter.fullText(), documents, sessionId));
    }

    /** Captures the retrieved documents off the finish-reason response (RAA writes them there). */
    private static void captureDocuments(
            ChatClientResponse response, AtomicReference<List<Document>> sink) {
        var docs = ResponseDocuments.of(response.chatResponse());
        if (!docs.isEmpty()) {
            sink.set(docs);
        }
    }

    /** Content delta of a streamed response, or empty string when this chunk carries no text. */
    private static String deltaText(ChatClientResponse response) {
        var chatResponse = response.chatResponse();
        var result = chatResponse == null ? null : chatResponse.getResult();
        if (result == null) {
            return "";
        }
        var text = result.getOutput().getText();
        return text == null ? "" : text;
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
        var matcher = CITED_PATTERN.matcher(text);
        if (!matcher.find()) {
            log.warn("{}: no CITED line in stream output", CITATION_LINE_MISSING_WARNING);
            conversationService.recordCitations(sessionId, List.of());
            return citationWarning();
        }
        // Answer prose = everything before the CITED line; it feeds the text-fragment overlap.
        var answer = text.substring(0, matcher.start()).strip();
        try {
            var indices = parseIndices(matcher.group(1));
            var citations = citationHydrator.hydrate(indices, documents, answer);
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
        var trimmed = inner.trim();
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
}
