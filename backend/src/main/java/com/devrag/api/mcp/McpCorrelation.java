package com.devrag.api.mcp;

import com.devrag.common.Mdc;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

/**
 * Shared correlation-ID handling for MCP tools (ADR-012 D12.5). Keeps the {@code @McpTool} starter
 * path and the bare-SDK handler path structurally identical: both read {@code _meta.correlationId},
 * fall back to a generated UUID, and bracket the work in MDC try/finally.
 */
final class McpCorrelation {

    private McpCorrelation() {}

    /** Reads {@code _meta.correlationId}; generates a UUID when the client omits it. */
    static String fromMeta(@Nullable Map<String, Object> meta) {
        Object id = meta == null ? null : meta.get(Mdc.CORRELATION_ID);
        return id != null ? id.toString() : UUID.randomUUID().toString();
    }

    /**
     * Resolves the correlation ID from {@code _meta}, binds it to MDC for the duration of {@code
     * body}, then restores the previous value (an HTTP-transport id set by {@code
     * CorrelationIdFilter}, or nothing in stdio mode). The resolved id is passed to {@code body}
     * for logging.
     */
    static <T> T withCorrelationId(@Nullable Map<String, Object> meta, Function<String, T> body) {
        String correlationId = fromMeta(meta);
        String prior = MDC.get(Mdc.CORRELATION_ID);
        MDC.put(Mdc.CORRELATION_ID, correlationId);
        try {
            return body.apply(correlationId);
        } finally {
            if (prior != null) {
                MDC.put(Mdc.CORRELATION_ID, prior);
            } else {
                MDC.remove(Mdc.CORRELATION_ID);
            }
        }
    }
}
