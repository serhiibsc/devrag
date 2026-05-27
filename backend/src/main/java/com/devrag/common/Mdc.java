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
}
