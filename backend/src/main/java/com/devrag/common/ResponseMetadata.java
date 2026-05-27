package com.devrag.common;

import java.util.List;

public record ResponseMetadata(
        String model,
        int chunksRetrieved,
        long retrievalMs,
        long llmMs,
        String quarkusRef,
        List<String> warnings) {}
