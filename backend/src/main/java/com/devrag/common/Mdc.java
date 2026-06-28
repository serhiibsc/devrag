package com.devrag.common;

import lombok.experimental.UtilityClass;

/**
 * MDC key names shared across HTTP filter, Kafka interceptors, and reactor context propagation.
 * Single source of truth — drift here breaks correlation-ID stitching.
 */
@UtilityClass
public class Mdc {

    /** MDC key carrying the request/event correlation ID. */
    public static final String CORRELATION_ID = "correlationId";

    /** HTTP header carrying the correlation ID (canonical form). */
    public static final String CORRELATION_ID_HEADER = "X-Correlation-Id";

    /** MDC key carrying the REST chat session ID (ADR-015 D7.7); absent on stateless/MCP paths. */
    public static final String SESSION_ID = "session.id";

    /** HTTP header carrying the REST chat session ID. */
    public static final String SESSION_ID_HEADER = "X-Session-Id";

    /**
     * HTTP header carrying the browser's conversation-scoping id (localStorage-minted). Scopes the
     * sidebar surface ({@code /api/conversations}) and tags chat turns so a conversation can be
     * listed/reopened. Guessable client id, not auth (ADR-017).
     */
    public static final String BROWSER_ID_HEADER = "X-Browser-Id";

    /** MDC key flagging the SSE streaming endpoint ({@code "true"}); absent → false (ADR-015). */
    public static final String STREAMING = "streaming";
}
