package com.devrag.api;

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

    /**
     * Injects the default ({@code @Primary}) ChatClient for the REST path (D7.4). Memory is added
     * per request by {@code RagService} when a session id is present — not baked into this client.
     */
    public QueryController(RagService ragService, ChatClient chatClient) {
        this.ragService = ragService;
        this.chatClient = chatClient;
    }

    @PostMapping(
            value = "/query",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public QueryResponse query(
            @Valid @RequestBody QueryRequest request,
            @RequestHeader(value = Mdc.SESSION_ID_HEADER, required = false)
                    @Nullable String sessionId) {
        log.debug(
                "POST /api/query correlationId={} sessionId={} query='{}'",
                MDC.get(Mdc.CORRELATION_ID),
                sessionId,
                request.query());
        return ragService.answer(request.withSessionId(sessionId), chatClient);
    }

    /**
     * SSE variant of {@link #query} (ADR-015 D7.1/D7.2). Returns a reactive type from the Servlet
     * stack: spring-webmvc's {@code ReactiveTypeHandler} drives the {@code Flux} over Tomcat async
     * — no WebFlux runtime, invariant #6 preserved. Delimited streaming: {@code token} events
     * during generation, then a terminal {@code citations} event (ADR-015 D7.2→c.2).
     *
     * <p>MDC ({@code session.id}, {@code streaming}) is owned by {@code CorrelationIdFilter};
     * reactor threads inherit it via automatic context propagation, so the controller sets nothing
     * here.
     */
    @PostMapping(
            value = "/query/stream",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(
            @Valid @RequestBody QueryRequest request,
            @RequestHeader(value = Mdc.SESSION_ID_HEADER, required = false)
                    @Nullable String sessionId) {
        log.debug(
                "POST /api/query/stream correlationId={} sessionId={} query='{}'",
                MDC.get(Mdc.CORRELATION_ID),
                sessionId,
                request.query());
        return ragService.streamAnswer(request.withSessionId(sessionId), chatClient);
    }
}
