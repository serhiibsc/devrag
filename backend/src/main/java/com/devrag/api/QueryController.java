package com.devrag.api;

import com.devrag.agent.ConversationService;
import com.devrag.agent.RagService;
import com.devrag.common.Mdc;
import com.devrag.common.QueryRequest;
import com.devrag.common.QueryResponse;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@Slf4j
@RestController
@RequestMapping("/api")
public class QueryController {

    private final RagService ragService;
    private final ChatClient chatClient;
    private final ConversationService conversations;

    public QueryController(
            RagService ragService, ChatClient chatClient, ConversationService conversations) {
        this.ragService = ragService;
        this.chatClient = chatClient;
        this.conversations = conversations;
    }

    @PostMapping(
            value = "/query",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public QueryResponse query(
            @Valid @RequestBody QueryRequest request,
            @RequestHeader(value = Mdc.SESSION_ID_HEADER, required = false)
                    @Nullable String sessionId,
            @RequestHeader(value = Mdc.BROWSER_ID_HEADER, required = false)
                    @Nullable String browserId) {
        log.debug(
                "POST /api/query correlationId={} sessionId={} query='{}'",
                MDC.get(Mdc.CORRELATION_ID),
                sessionId,
                request.query());
        trackConversation(browserId, sessionId, request.query());
        var response = ragService.answer(request.withSessionId(sessionId), chatClient);
        conversations.recordCitations(sessionId, response.citations());
        return response;
    }

    /**
     * SSE variant of {@link #query}. Returns a reactive type from the Servlet stack:
     * spring-webmvc's {@code ReactiveTypeHandler} drives the {@code Flux} over Tomcat async — no
     * WebFlux runtime.
     */
    @PostMapping(
            value = "/query/stream",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(
            @Valid @RequestBody QueryRequest request,
            @RequestHeader(value = Mdc.SESSION_ID_HEADER, required = false)
                    @Nullable String sessionId,
            @RequestHeader(value = Mdc.BROWSER_ID_HEADER, required = false)
                    @Nullable String browserId) {
        log.debug(
                "POST /api/query/stream correlationId={} sessionId={} query='{}'",
                MDC.get(Mdc.CORRELATION_ID),
                sessionId,
                request.query());
        trackConversation(browserId, sessionId, request.query());
        return ragService.streamAnswer(request.withSessionId(sessionId), chatClient);
    }

    /**
     * Records the turn for the sidebar (title + recency) when the client supplies both a browser id
     * and a session/conversation id. Best-effort and non-blocking (the service runs it on a virtual
     * thread); session-less and MCP paths carry neither header and are skipped.
     */
    private void trackConversation(
            @Nullable String browserId, @Nullable String sessionId, String query) {
        if (browserId != null && sessionId != null) {
            conversations.recordTurn(browserId, sessionId, query);
        }
    }
}
