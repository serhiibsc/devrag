package com.devrag.api;

import static com.devrag.common.Mdc.CORRELATION_ID;
import static com.devrag.common.Mdc.CORRELATION_ID_HEADER;
import static com.devrag.common.Mdc.SESSION_ID;
import static com.devrag.common.Mdc.SESSION_ID_HEADER;
import static com.devrag.common.Mdc.STREAMING;
import static org.apache.commons.lang3.StringUtils.isBlank;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.jspecify.annotations.NonNull;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Sets the request-scoped MDC context once per request and clears it on unwind — all three keys in
 * one place so set and clear share a lifecycle: {@code correlationId} (echoed header, generated if
 * absent), {@code session.id} ({@code X-Session-Id}), and {@code streaming} (SSE endpoint).
 *
 * <p>Reactor threads spawned by the streaming {@code Flux} are cleaned by automatic context
 * propagation (the registered {@code ThreadLocalAccessor} resets each key), so no per-Flux cleanup.
 */
@Component
public class RequestMdcFilter extends OncePerRequestFilter {

    /** Matches the SSE endpoint ({@code POST /api/query/stream}); tolerates any context path. */
    private static final String STREAM_PATH_SUFFIX = "/query/stream";

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        var id = request.getHeader(CORRELATION_ID_HEADER);
        if (isBlank(id)) {
            id = UUID.randomUUID().toString();
        }
        MDC.put(CORRELATION_ID, id);
        response.setHeader(CORRELATION_ID_HEADER, id);

        var sessionId = request.getHeader(SESSION_ID_HEADER);
        if (!isBlank(sessionId)) {
            MDC.put(SESSION_ID, sessionId);
        }
        if (request.getRequestURI().endsWith(STREAM_PATH_SUFFIX)) {
            MDC.put(STREAMING, "true");
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(CORRELATION_ID);
            MDC.remove(SESSION_ID);
            MDC.remove(STREAMING);
        }
    }
}
